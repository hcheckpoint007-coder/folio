package folio

import java.io.File
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * How the existing merge copes with typing on two devices, measured. This is the evidence the sync
 * brief asks for before a text CRDT is considered: adopt one only if this merge fails real typing.
 */
class TypingMergeTest {
    private fun twoDevices(rounds: Int, edit: (Random, String, Boolean) -> String): Triple<Int, Int, Boolean> {
        var conflicts = 0
        var lostWords = 0
        var equal = true
        profiles { home ->
            Store(File(home, "mac")).use { mac -> Store(File(home, "tab")).use { tab ->
                mac.save(Doc(id = "n", text = (1..8).joinToString("") { "Paragraph $it.\n\n" }))
                mac.deliver(tab)
                val random = Random(11)
                repeat(rounds) { round ->
                    val a = mac.get("n")!!
                    val b = tab.get("n")!!
                    val wordA = "mac$round"
                    val wordB = "tab$round"
                    mac.save(a.copy(text = edit(random, a.text, true).replace("\u0000", wordA)), a)
                    tab.save(b.copy(text = edit(random, b.text, false).replace("\u0000", wordB)), b)
                    mac.deliver(tab); tab.deliver(mac); mac.deliver(tab)
                    val heads = mac.conflicts().filter { it.doc.id == "n" }
                    if (heads.isNotEmpty()) {
                        conflicts++
                        // Both versions are kept. Count a word as lost only if no kept version has it.
                        if (heads.none { wordA in it.doc.text } || heads.none { wordB in it.doc.text }) lostWords++
                        // The person keeps the tablet's wording and types the other word in again.
                        val keep = heads.first { wordB in it.doc.text }.doc
                        mac.resolve(keep.copy(text = keep.text + wordA + "\n"))
                        mac.deliver(tab); tab.deliver(mac)
                    } else {
                        val text = mac.get("n")!!.text
                        if (wordA !in text || wordB !in text) lostWords++
                    }
                    if (mac.get("n") != tab.get("n")) equal = false
                }
            } }
        }
        return Triple(conflicts, lostWords, equal)
    }

    private fun appendToParagraph(text: String, paragraph: Int): String {
        val lines = text.split("\n").toMutableList()
        val at = lines.withIndex().filter { it.value.startsWith("Paragraph") }.map { it.index }[paragraph]
        lines[at] = lines[at] + " \u0000"
        return lines.joinToString("\n")
    }

    @Test fun typingOnTwoDevicesMeasured() {
        val rounds = 200
        // One person moving between devices: each edit follows a sync. Modelled as edits in turn.
        var turnConflicts = 0
        profiles { home ->
            Store(File(home, "mac")).use { mac -> Store(File(home, "tab")).use { tab ->
                mac.save(Doc(id = "n", text = "Start\n"))
                mac.deliver(tab)
                repeat(rounds) { i ->
                    val (from, to) = if (i % 2 == 0) mac to tab else tab to mac
                    val doc = from.get("n")!!
                    from.save(doc.copy(text = doc.text + "word$i "), doc)
                    from.deliver(to); to.deliver(from)
                    turnConflicts += from.conflicts().size
                }
                assertEquals(mac.get("n"), tab.get("n"))
                assertEquals(rounds, Regex("word\\d+ ").findAll(mac.get("n")!!.text).count())
            } }
        }
        // Two people, or one person with both devices in hand, typing at once between two syncs.
        val apart = twoDevices(rounds) { r, text, mac -> appendToParagraph(text, if (mac) r.nextInt(0, 4) else r.nextInt(4, 8)) }
        val same = twoDevices(rounds) { _, text, _ -> appendToParagraph(text, 2) }
        val mixed = twoDevices(rounds) { r, text, _ -> appendToParagraph(text, r.nextInt(0, 8)) }
        println("TYPING $rounds rounds each. In turn: $turnConflicts conflicts. At once in different paragraphs: ${apart.first} conflicts, " +
            "${apart.second} words lost. At once in the same paragraph: ${same.first} conflicts, ${same.second} words lost. " +
            "At once in a random paragraph of eight: ${mixed.first} conflicts, ${mixed.second} words lost.")
        assertEquals(0, turnConflicts)
        assertEquals(0, apart.first, "Typing in different paragraphs merges by itself")
        assertEquals(0, apart.second + same.second + mixed.second, "No word is ever lost: a conflict keeps both versions")
        assertTrue(apart.third && same.third && mixed.third, "The devices agree after every round")
        assertEquals(rounds, same.first, "The same line typed on both devices at once always needs a choice with this merge")
    }
}
