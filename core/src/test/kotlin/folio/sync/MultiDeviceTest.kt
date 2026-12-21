package folio

import folio.transport.*
import java.io.File
import java.net.InetAddress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate

/**
 * Several Android devices on one Mac and one Android device on several Macs, over real pinned TLS on
 * this machine. Each installation has its own credential and its own receipts.
 */
class MultiDeviceTest {
    private val loop: InetAddress = InetAddress.getByName("127.0.0.1")

    private class Mac(home: File, name: String, saved: (String?) -> Unit = {}, existing: String? = null) : AutoCloseable {
        val cert: HeldCertificate = HeldCertificate.Builder().commonName("Folio $name").build()
        val context = HandshakeCertificates.Builder().heldCertificate(cert).build().sslContext()
        val store = Store(File(home, name))
        val pairing = Pairing(saved, existing)
        val host = Host(context, InetAddress.getByName("127.0.0.1"), 0, pairing, store) {}
        fun invitation() = Endpoint("127.0.0.1", host.port, fingerprint(cert.certificate), pairing.invite())
        override fun close() { host.close(); store.close() }
    }

    private fun Store.write(id: String, text: String) = save(Doc(id = id, title = id, text = text))

    @Test fun twoTabletsOnOneMacEachSyncBothWaysWithTheirOwnReceipts() = profiles { home ->
        Mac(home, "mac").use { mac ->
            Store(File(home, "a")).use { a ->
                Store(File(home, "b")).use { b ->
                    val linkA = Peer(mac.invitation()).pair("Galaxy Tab")
                    val linkB = Peer(mac.invitation()).pair("Pixel phone")
                    assertTrue(linkA.credential != linkB.credential, "never one credential shared between devices")
                    assertEquals(listOf("Galaxy Tab", "Pixel phone"), mac.pairing.devices().map { it.name })
                    a.write("from-a", "Tablet A")
                    b.write("from-b", "Phone B")
                    mac.store.write("from-mac", "Mac")
                    repeat(2) {
                        Peer(linkA).use { it.sync(a) }
                        Peer(linkB).use { it.sync(b) }
                    }
                    for (store in listOf(mac.store, a, b)) assertEquals(setOf("from-a", "from-b", "from-mac"), store.list().map { it.id }.toSet())
                    assertEquals(mac.store.inventory(), a.inventory())
                    assertEquals(mac.store.inventory(), b.inventory())
                    val (devA, devB) = mac.pairing.devices()
                    assertEquals(0, mac.store.peerState(devA.peer)!!.pending)
                    assertEquals(0, mac.store.peerState(devB.peer)!!.pending)
                    // A new note on the Mac is owed to each device separately until each confirms it.
                    mac.store.write("later", "Only A has synced since")
                    Peer(linkA).use { it.sync(a) }
                    assertEquals(0, mac.store.peerState(devA.peer)!!.pending)
                    assertEquals(1, mac.store.peerState(devB.peer)!!.pending, "B's receipt is not A's")
                    assertEquals(Link.WAITING, hostStatus(mac.store, mac.pairing.devices().map { it.peer }, 0).link,
                        "the Mac never says synced while any device is still owed a change")
                }
            }
        }
    }

    private fun until(what: String, limit: Long = 10_000, done: () -> Boolean) {
        val end = System.nanoTime() + limit * 1_000_000
        while (!done()) { assertTrue(System.nanoTime() < end, "Not reached: $what"); Thread.sleep(10) }
    }

    // Found by pairing the real app with two Macs: the note was owed to the first Mac, but nothing told its sync.
    @Test fun aTabletPassesOneMacsNoteToTheOtherByItselfAndNeverCallsItSyncedBefore() = profiles { home ->
        Mac(home, "mac1").use { one -> Mac(home, "mac2").use { two -> Store(File(home, "tab")).use { tab ->
            val linkOne = Peer(one.invitation()).pair("Tab"); val linkTwo = Peer(two.invitation()).pair("Tab")
            val second = macPeer(linkTwo.pin)
            val seen = java.util.concurrent.CopyOnWriteArrayList<Pair<String, SyncStatus>>()
            SyncCoordinator(tab, endpoint = { linkOne }, status = { seen += "mac" to it }).use { first -> SyncCoordinator(tab, endpoint = { linkTwo }, status = { seen += second to it }, peer = second).use { other ->
                first.wake(true); other.wake(true)
                until("both connected") { first.latest.listening && other.latest.listening && first.latest.pending == 0 && other.latest.pending == 0 }
                two.store.write("from-two", "written on the second Mac")
                until("the first Mac has the second Mac's note") { one.store.get("from-two") != null }
                until("and has confirmed it") { tab.peerState("mac")!!.pending == 0 && first.latest.link == Link.SYNCED && first.latest.pending == 0 }
                one.store.write("from-one", "and the other way")
                until("the second Mac has the first Mac's note") { two.store.get("from-one") != null }
                until("both level") { tab.peerState("mac")!!.pending == 0 && tab.peerState(second)!!.pending == 0 }
                assertTrue(seen.none { (_, s) -> s.link == Link.SYNCED && s.pending > 0 }, "synced was never shown with a change waiting")
            } }
        } } }
    }

    @Test fun aMacPassesOneTabletsNoteToTheOtherByItself() = profiles { home ->
        Mac(home, "mac").use { mac -> Store(File(home, "a")).use { a -> Store(File(home, "b")).use { b ->
            val linkA = Peer(mac.invitation()).pair("A"); val linkB = Peer(mac.invitation()).pair("B")
            SyncCoordinator(a, endpoint = { linkA }).use { ca -> SyncCoordinator(b, endpoint = { linkB }).use { cb ->
                ca.wake(true); cb.wake(true)
                until("both connected") { ca.latest.listening && cb.latest.listening }
                a.write("from-a", "written on A")
                until("B has A's note") { b.get("from-a") != null }
                until("the Mac owes nobody") { mac.pairing.devices().all { mac.store.peerState(it.peer)!!.pending == 0 } }
            } }
        } } }
    }

    @Test fun revokingOneDeviceLeavesTheOtherPairedAndWorking() = profiles { home ->
        Mac(home, "mac").use { mac ->
            Store(File(home, "a")).use { a ->
                Store(File(home, "b")).use { b ->
                    val linkA = Peer(mac.invitation()).pair("A")
                    val linkB = Peer(mac.invitation()).pair("B")
                    Peer(linkA).use { it.sync(a) }; Peer(linkB).use { it.sync(b) }
                    val gone = assertNotNull(mac.pairing.revoke(mac.pairing.devices().single { it.name == "B" }.id))
                    mac.store.forgetPeer(gone.peer)
                    assertFailsWith<AccessDenied> { Peer(linkB).use { it.sync(b) } }
                    a.write("still", "A keeps syncing")
                    Peer(linkA).use { it.sync(a) }
                    assertNotNull(mac.store.get("still"))
                    assertEquals(listOf("A"), mac.pairing.devices().map { it.name })
                    assertNull(mac.store.peerState(gone.peer), "nothing is kept owed to a revoked device")
                }
            }
        }
    }

    @Test fun oneTabletWithTwoMacsKeepsBothUpToDateIndependently() = profiles { home ->
        Mac(home, "office").use { office ->
            Mac(home, "home").use { house ->
                Store(File(home, "tab")).use { tab ->
                    val toOffice = Peer(office.invitation()).pair("Tab")
                    val toHome = Peer(house.invitation()).pair("Tab")
                    val officePeer = MAC
                    val homePeer = "$MAC:${toHome.pin.take(16)}"
                    tab.write("note", "Written on the tablet")
                    Peer(toOffice, officePeer).use { it.sync(tab) }
                    assertNotNull(office.store.get("note"))
                    assertNull(house.store.get("note"), "the second Mac has not synced yet")
                    assertEquals(0, tab.peerState(officePeer)!!.pending)
                    assertEquals(1, tab.peerState(homePeer)?.pending ?: 1, "still owed to the home Mac")
                    Peer(toHome, homePeer).use { it.sync(tab) }
                    assertNotNull(house.store.get("note"))
                    house.store.write("from-home", "Written at home")
                    Peer(toHome, homePeer).use { it.sync(tab) }
                    Peer(toOffice, officePeer).use { it.sync(tab) }
                    assertNotNull(office.store.get("from-home"), "what one Mac wrote reaches the other through the tablet")
                    assertEquals(office.store.inventory(), house.store.inventory())
                    assertEquals(0, tab.peerState(officePeer)!!.pending)
                    assertEquals(0, tab.peerState(homePeer)!!.pending)
                }
            }
        }
    }

    @Test fun anInvitationWorksOnceExpiresAndIsNeverAcceptedForTheWrongMac() = profiles { home ->
        var clock = 0L
        Mac(home, "one").use { one ->
            Mac(home, "two").use { two ->
                val invite = one.invitation()
                Peer(invite).pair("first")
                assertFailsWith<AccessDenied>("replay") { Peer(invite).pair("again") }
                // An invitation for one Mac shown to another Mac's address is refused by the pin.
                val wrong = Endpoint("127.0.0.1", two.host.port, invite.pin, two.pairing.invite())
                assertFailsWith<Exception>("wrong Mac") { Peer(wrong).pair("x") }
                assertEquals(1, one.pairing.devices().size)
                assertEquals(0, two.pairing.devices().size)
            }
        }
        // Expiry, with a clock the test controls.
        val pairing = Pairing({}, null, now = { clock })
        val token = pairing.invite()
        clock += java.util.concurrent.TimeUnit.MINUTES.toNanos(6)
        assertNull(pairing.accept(token, "late"))
        assertFalse(pairing.paired())
    }

    @Test fun aPairingFromAnEarlierReleaseKeepsWorkingAndKeepsWhatItWasOwed() = profiles { home ->
        // What 8.3 stored: one bare credential, deliveries recorded under the name "tablet".
        val legacyCredential = "A".repeat(43)
        var stored: String? = legacyCredential
        Store(File(home, "mac")).use { it.registerPeer(TABLET); it.write("owed", "Before the upgrade") }
        Mac(home, "mac", saved = { stored = it }, existing = legacyCredential).use { mac ->
            val device = mac.pairing.devices().single()
            assertEquals(LEGACY_DEVICE, device.id)
            assertEquals(TABLET, device.peer, "the old peer name, so its delivery rows still count")
            assertEquals(1, mac.store.peerState(TABLET)!!.pending)
            Store(File(home, "tab")).use { tab ->
                val link = Endpoint("127.0.0.1", mac.host.port, fingerprint(mac.cert.certificate), legacyCredential)
                Peer(link).use { it.sync(tab) }
                assertNotNull(tab.get("owed"))
                assertEquals(0, mac.store.peerState(TABLET)!!.pending)
                // A second device can now be added beside it.
                Peer(mac.invitation()).pair("New phone")
                assertEquals(2, mac.pairing.devices().size)
                assertTrue(stored!!.startsWith("folio-devices-2"), "saved in the new format once a device is added")
                // And the saved record reads back the same.
                val again = Pairing({}, stored)
                assertEquals(mac.pairing.devices().map { it.id to it.name }, again.devices().map { it.id to it.name })
                assertTrue(again.authorized(legacyCredential))
            }
        }
    }

    @Test fun aDeviceNameIsALabelOnly() {
        assertEquals("Tablet", deviceName(null))
        assertEquals("Lab tablet two", deviceName("Lab\ttablet\ntwo"))
        assertEquals(40, deviceName("x".repeat(100)).length)
        val pairing = Pairing({}, null)
        val d = assertNotNull(pairing.accept(pairing.invite(), "Old name"))
        assertTrue(pairing.rename(d.id, "New name"))
        assertEquals("New name", pairing.devices().single().name)
        assertEquals(d.peer, pairing.devices().single().peer, "renaming never changes whose receipts are whose")
    }
}
