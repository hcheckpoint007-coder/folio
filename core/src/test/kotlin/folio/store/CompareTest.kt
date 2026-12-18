package folio

import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlin.test.*

/** Visual history and selective recovery, on synthetic notebooks. */
class CompareTest {
    private fun mark(id: String, page: Int = 0, order: Long = 0, x: Float = 10f, group: String? = null,
                     link: String? = null) = Stroke(id = id, page = page, order = order, group = group, link = link,
        samples = listOf(Sample(x, 10f, 0, .3f, .2f, 1f), Sample(x + 30, 40f, 9, .8f, .1f, 1.2f)))

    @Test fun equalCountsWithDifferentDrawingsAreNotTheSame() {
        val before = listOf(mark("a"), mark("b", x = 80f))
        val redrawn = listOf(mark("a"), mark("b", x = 81f))
        assertEquals(1, diffInk(before, redrawn).changed.size)
        assertFalse(diffInk(before, redrawn).drawingSame)
        val replaced = listOf(mark("a"), mark("c", x = 80f))
        val d = diffInk(before, replaced)
        assertEquals(before.size, replaced.size)
        assertEquals(listOf("c"), d.added.map { it.id })
        assertEquals(listOf("b"), d.removed.map { it.id })
        assertTrue(diffInk(before, before).same)
        val pressure = listOf(mark("a"), mark("b", x = 80f).let { it.copy(samples = it.samples.map { p -> p.copy(pressure = .9f) }) })
        assertEquals(1, diffInk(before, pressure).changed.size, "Pressure is part of the drawing")
    }

    @Test fun aMovedGroupIsReportedAsMovedAndATranscriptAsRelabeled() {
        val before = listOf(mark("a", group = "g"), mark("b", group = "g"), mark("c"))
        val after = before.map { if (it.group == "g") it.copy(dx = 50f, dy = -20f, scale = 1.2f) else it.copy(transcript = "c") }
        val d = diffInk(before, after)
        assertEquals(setOf("a", "b"), d.moved.map { it.second.id }.toSet())
        assertTrue(d.changed.isEmpty())
        assertEquals(listOf("c"), d.relabeled.map { it.first.id })
        assertEquals("2 moved, 1 relabeled", d.describe())
    }

    @Test fun multiPageEditsArePairedByTheSheetTheyWereMadeOn() = profiles { home ->
        Store(File(home, "lib")).use { store ->
            val first = store.save(Doc(id = "nb", pages = 3, strokes = listOf(mark("p0"), mark("p1", 1), mark("p2", 2)))).doc
            val moved = store.save(store.changePages(first, PageEdit.MOVE, 2, 0)).doc
            val edited = store.save(moved.copy(strokes = moved.strokes.map {
                if (it.id == "p1") it.copy(dx = 9f) else it } + mark("new", 0, 9, x = 200f))).doc
            val old = store.history("nb").last()
            assertEquals(first, old.doc)
            val map = pairPages(old.doc, store.pageIds(old), edited, store.pageIds(edited))
            assertTrue(map.certain)
            assertEquals(PagePair(2, 0, PageMatch.NAMED), map.forCurrent(0))
            assertEquals(PagePair(0, 1, PageMatch.NAMED), map.forCurrent(1))
            val diffs = map.pairs.map { diffPages(old.doc, edited, it) }
            assertEquals(listOf("1 added", "Same ink", "1 moved"), diffs.map { it.describe() },
                "Reordered pages are never compared with unrelated pages")
        }
    }

    @Test fun pagesWithoutNamesAreUncertainUnlessInkOrPositionSettlesThem() {
        val two = Doc(id = "nb", pages = 2, strokes = listOf(mark("a"), mark("b", 1)))
        val same = pairPages(two, emptyList(), two.copy(strokes = two.strokes + mark("c", 1, 2)), emptyList())
        assertTrue(same.certain)
        assertEquals(PageMatch.POSITION, same.pairs.first().match)
        val swapped = two.copy(pages = 3, strokes = listOf(mark("a", 2), mark("b", 0)))
        val byInk = pairPages(two, emptyList(), swapped, emptyList())
        assertEquals(PagePair(1, 0, PageMatch.INK), byInk.forCurrent(0))
        assertEquals(PagePair(0, 2, PageMatch.INK), byInk.forCurrent(2))
        assertEquals(PageMatch.UNCERTAIN, byInk.forCurrent(1)!!.match)
        assertFalse(byInk.certain, "A blank page added among unnamed pages needs the person's choice")
        val blank = pairPages(Doc(id = "x", pages = 2), listOf("p", "q"), Doc(id = "x", pages = 3), listOf("r", "s", "t"))
        assertFalse(blank.certain)
    }

    @Test fun copiedInkGetsFreshIdsKeepsGroupsOrderPressureAndGeometry() {
        val current = Doc(id = "nb", pages = 2, strokes = listOf(mark("keep", 1, 40)))
        val chosen = listOf(mark("y", 0, 9, group = "g").copy(dx = 5f, scale = 1.5f, transcript = "word"),
            mark("x", 0, 3, group = "g"), mark("z", 0, 7, group = "h", link = "folio://doc/other"))
        val copies = copyInk(chosen, current, 1)
        assertEquals(listOf(41L, 42L, 43L), copies.map { it.order })
        assertEquals(listOf("x", "z", "y").map { id -> chosen.first { it.id == id }.samples }, copies.map { it.samples })
        assertTrue(copies.none { c -> c.id in chosen.map { it.id } || c.id == "keep" })
        assertEquals(3, copies.map { it.id }.toSet().size)
        assertEquals(copies[0].group, copies[2].group)
        assertNotEquals(copies[0].group, copies[1].group)
        assertNotEquals("g", copies[0].group)
        assertEquals(listOf(1, 1, 1), copies.map { it.page })
        assertEquals(1.5f, copies[2].scale); assertEquals(5f, copies[2].dx); assertEquals("word", copies[2].transcript)
        assertEquals("folio://doc/other", copies[1].link)
        current.copy(strokes = current.strokes + copies).validate()
    }

    @Test fun linksIntoTheOldVersionAreFlaggedBeforeCopying() {
        val old = Doc(id = "nb", strokes = listOf(mark("target"), mark("pointer", link = "folio://stroke/target"),
            mark("out", link = "folio://doc/elsewhere")), excerpts = listOf(Excerpt(id = "e", sourceId = "nb", hash = "h", page = 0,
            label = "p", rects = emptyList())))
        val now = Doc(id = "nb", strokes = listOf(mark("other")))
        assertEquals(listOf("pointer"), ambiguousLinks(old.strokes, old, now).map { it.id })
        assertTrue(ambiguousLinks(old.strokes, old, old).isEmpty())
    }

    @Test fun restoreAsCopyNamesEverythingAfreshAndNeverRelaxesPrivacy() = profiles { home ->
        val old = Doc(id = "nb", title = "Lab", localOnly = false, pinned = true, pageIds = listOf("s1"),
            strokes = listOf(mark("a", group = "g"), mark("b", group = "g")),
            excerpts = listOf(Excerpt(id = "e", sourceId = "nb", hash = "a".repeat(64), page = 0, label = "p", rects = emptyList())))
        val copy = old.restoredCopy(old.copy(localOnly = true), "Lab (restored)")
        assertNotEquals(old.id, copy.id)
        assertTrue(copy.localOnly)
        assertFalse(copy.pinned)
        assertTrue(copy.pageIds.isEmpty())
        assertTrue(copy.strokes.none { s -> s.id in setOf("a", "b") })
        assertEquals(1, copy.strokes.map { it.group }.toSet().size)
        assertNotEquals("g", copy.strokes.first().group)
        assertEquals(copy.id, copy.excerpts.single().sourceId)
        assertEquals(old.strokes.map { it.samples }, copy.strokes.map { it.samples })
        Store(File(home, "lib")).use { store ->
            store.save(old.copy(localOnly = true))
            store.save(copy)
            assertEquals(2, store.list().size)
            assertEquals(old.copy(localOnly = true), store.get("nb"), "The current document is untouched")
        }
    }

    @Test fun aChangeFromAnotherDeviceDuringPreviewIsNoticedBeforeWriting() = profiles { home ->
        Store(File(home, "tab")).use { tab ->
            Store(File(home, "mac")).use { mac ->
                val base = tab.save(Doc(id = "nb", strokes = listOf(mark("a")))).doc
                tab.deliver(mac)
                val previewed = tab.headId("nb")!!
                assertEquals(listOf(previewed), tab.headIds("nb"))
                mac.save(mac.get("nb")!!.copy(strokes = listOf(mark("a"), mark("remote", order = 2))))
                mac.deliver(tab)
                assertNotEquals(listOf(previewed), tab.headIds("nb"), "Copying must be refused and the preview refreshed")
                // Both edit offline: two heads. Neither may be overwritten by a recovery.
                tab.save(tab.get("nb")!!.copy(title = "Tablet"))
                mac.save(mac.get("nb")!!.copy(title = "Mac"))
                mac.deliver(tab)
                assertEquals(2, tab.headIds("nb").size)
                assertEquals(base.id, tab.get("nb")!!.id)
            }
        }
    }

    @Test fun recoveredInkSurvivesARestartAndReadsInAnOlderRelease() = profiles { home ->
        val root = File(home, "lib")
        val old = Doc(id = "nb", strokes = listOf(mark("gone", group = "g")))
        lateinit var copies: List<Stroke>
        Store(root).use { store ->
            store.save(old)
            val now = store.save(old.copy(strokes = emptyList())).doc
            copies = copyInk(store.history("nb").last().doc.strokes, now, 0)
            store.save(now.copy(strokes = now.strokes + copies))
        }
        Store(root).use { store ->
            assertEquals(copies, store.get("nb")!!.strokes)
            // A release that rejects unknown keys still reads every recovered stroke: no new fields exist.
            val strict = Json { encodeDefaults = true }
            val text = strict.encodeToString(Doc.serializer(), store.get("nb")!!)
            val known082 = setOf("id", "title", "kind", "text", "project", "notebook", "tags", "pinned", "deleted",
                "localOnly", "pdfHash", "source", "pages", "pageText", "bookmarks", "strokes", "excerpts", "frames", "pageIds")
            val strokeKeys = setOf("id", "page", "tool", "color", "width", "samples", "outlines", "brushVersion", "order",
                "group", "transcript", "link", "dx", "dy", "scale")
            val json = Json.parseToJsonElement(text).jsonObject
            assertTrue(known082.containsAll(json.keys), json.keys.toString())
            for (s in json["strokes"]!!.jsonArray) assertTrue(strokeKeys.containsAll(s.jsonObject.keys))
            assertEquals(store.get("nb"), strict.decodeFromString(Doc.serializer(), text))
        }
    }

    @Test fun aFailedRecoveryLeavesTheCurrentWorkExactlyAsItWas() = profiles { home ->
        Store(File(home, "lib")).use { store ->
            val now = store.save(Doc(id = "nb", strokes = listOf(mark("a")))).doc
            val head = store.headId("nb")
            val broken = now.copy(strokes = now.strokes + mark("a"))
            assertFails { store.save(broken, now) }
            assertEquals(head, store.headId("nb"))
            assertEquals(now, store.get("nb"))
        }
    }

    @Test fun linksBetweenThingsCopiedTogetherFollowTheCopies() {
        val a = Stroke(id = "a", page = 0, order = 1, samples = listOf(Sample(1f, 1f)), link = "folio://stroke/b")
        val b = Stroke(id = "b", page = 0, order = 2, samples = listOf(Sample(2f, 2f)), link = "folio://doc/elsewhere")
        val into = Doc(id = "n", strokes = emptyList())
        val copies = copyInk(listOf(a, b), into, 0)
        val newB = copies.single { it.order == 2L }
        assertEquals("folio://stroke/${newB.id}", copies.single { it.order == 1L }.link)
        assertEquals("folio://doc/elsewhere", newB.link)

        val e = Excerpt(id = "e", sourceId = "n", hash = "h", page = 0, label = "1", rects = emptyList())
        val old = Doc(id = "n", text = "See [p. 1](folio://excerpt/e) and [ink](folio://stroke/a).",
            strokes = listOf(a.copy(link = "folio://excerpt/e")), excerpts = listOf(e))
        val copy = old.restoredCopy(old, "Copy")
        val ne = copy.excerpts.single()
        val ns = copy.strokes.single()
        assertEquals("See [p. 1](folio://excerpt/${ne.id}) and [ink](folio://stroke/${ns.id}).", copy.text)
        assertEquals("folio://excerpt/${ne.id}", ns.link)
        assertEquals(copy.id, ne.sourceId)
    }
}
