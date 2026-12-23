package folio.answer

import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.*

/** What the record of requests says a request cost. */
class RecordTest {
    private val file = File(createTempDirectory("folio-record").toFile(), "purse.json"); private val purse = Purse(file)
    @AfterTest fun clean() { file.parentFile.deleteRecursively() }
    private fun said(id: String) = Purse(file).entries().first { it.id == id }.cost

    @Test fun aRequestWhosePriceNobodyKnewIsNeverCalledFree() {
        for (route in listOf("Claude", "OpenRouter")) { purse.allow(route, true)
            purse.reserve("$route-1", route, "some-model", null); assertEquals("On its way, cost not known", said("$route-1")); purse.done("$route-1", null, 900, 120, 10); assertTrue("not known" in said("$route-1"), said("$route-1"))
            purse.reserve("$route-2", route, "some-model", null); purse.unknown("$route-2", 10); assertTrue("not known" in said("$route-2") && "$0" !in said("$route-2"), said("$route-2"))
            purse.reserve("$route-3", route, "some-model", null); purse.refused("$route-3", 10); assertEquals("Refused, nothing charged", said("$route-3"))
            purse.reserve("$route-4", route, "some-model", null); purse.free("$route-4"); assertEquals("Not sent", said("$route-4"))
            // A service that does say afterwards what it charged is believed.
            purse.reserve("$route-5", route, "some-model", null); purse.done("$route-5", 12_000_000, 900, 120, 10); assertEquals(Purse.dollars(12_000_000), said("$route-5")) }
    }
    @Test fun whatIsFreeOrPaidByAPlanSaysSo() {
        purse.reserve("a", "OpenRouter", "openrouter/free", 0); purse.done("a", null, 1, 1, 1); assertEquals("Free", said("a"))
        purse.reserve("b", "Ollama", "local", 0); purse.done("b", null, 1, 1, 1); assertEquals("Free", said("b"))
        purse.reserve("c", "ChatGPT", "gpt", null, plan = true); purse.done("c", null, 1, 1, 1); assertEquals("Your plan", said("c"))
        purse.reserve("d", "OpenRouter", "paid", 20_000_000); assertEquals("On its way, up to ${Purse.dollars(20_000_000)}", said("d")); purse.unknown("d", 1); assertEquals("Not known, up to ${Purse.dollars(20_000_000)}", said("d"))
    }
    /** Records kept by earlier versions do not say whether the price was known. */
    @Test fun anOlderRecordIsReadTheSameWay() {
        file.writeText("""{"entries":[{"id":"x","at":1,"route":"Claude","model":"m","reserved":0,"state":"DONE"},{"id":"y","at":1,"route":"OpenRouter","model":"openrouter/free","reserved":0,"state":"DONE"}]}""")
        assertTrue("not known" in said("x"), said("x")); assertEquals("Free", said("y"))
    }
}
