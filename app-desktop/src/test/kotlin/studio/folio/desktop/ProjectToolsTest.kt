package studio.folio.desktop

import folio.*
import folio.assistant.*
import java.awt.GraphicsEnvironment
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.swing.SwingUtilities
import org.junit.Assume.assumeFalse
import kotlin.test.*

class ProjectToolsTest {
    @Test fun queuedEditsPreserveUnseenPeerInk() {
        assumeFalse(GraphicsEnvironment.isHeadless())
        val dir = Files.createTempDirectory("folio-peer-ui-").toFile()
        try {
            val store = Store(dir)
            val original = Doc(kind=Kind.DRAFT,text="Start")
            store.save(original)
            val peer = Stroke(samples=listOf(Sample(1f,2f)))
            store.save(original.copy(strokes=listOf(peer)),original)
            val done = CountDownLatch(1)
            SwingUtilities.invokeAndWait {
                val desk=Desk(store,listOf(original),Settings()) {}
                desk.open(original.id)
                desk.change(original.copy(text="Start now"))
                desk.change(original.copy(text="Start now and continue"))
                desk.close { done.countDown() }
            }
            assertTrue(done.await(12,TimeUnit.SECONDS))
            Store(dir).use {
                val recovered=assertNotNull(it.get(original.id))
                assertEquals("Start now and continue",recovered.text)
                assertEquals(listOf(peer),recovered.strokes)
                assertTrue(it.conflicts().isEmpty())
            }
        } finally { dir.deleteRecursively() }
    }

    @Test fun quotingIntoPublicDraftCreatesPrivateDestination() {
        assumeFalse(GraphicsEnvironment.isHeadless())
        val dir=Files.createTempDirectory("folio-private-quote-").toFile()
        try {
            val store=Store(dir)
            val paper=Doc(project="Restricted",localOnly=true)
            val draft=Doc(kind=Kind.DRAFT,text="No quote")
            store.save(paper)
            store.save(draft)
            val done=CountDownLatch(1)
            SwingUtilities.invokeAndWait {
                val desk=Desk(store,store.list(),Settings()) {}
                try {
                    desk.open(draft.id)
                    desk.insertInDraft("Sensitive quotation",paper)
                    assertTrue(desk.doc!!.localOnly)
                    assertNotEquals(draft.id,desk.current)
                } finally { desk.close { done.countDown() } }
            }
            assertTrue(done.await(12,TimeUnit.SECONDS))
            Store(dir).use {
                assertEquals(draft,it.get(draft.id))
                assertTrue(it.list().single { d -> d.text=="Sensitive quotation" }.localOnly)
                assertEquals(1,it.inventory().size)
            }
        } finally { dir.deleteRecursively() }
    }

    @Test fun queuePinAndForcedPrivacySurviveReopening() {
        assumeFalse(GraphicsEnvironment.isHeadless())
        val dir = Files.createTempDirectory("folio-project-ui-").toFile()
        try {
            val store = Store(dir)
            val source = store.sample()
            val first = source.strokes.first()
            val note = Answer("Check the interval",Usage(),emptyList()).asNote(source,Request("graph","review"))
            val persisted = CountDownLatch(1)
            val closed = CountDownLatch(1)
            lateinit var desk: Desk
            SwingUtilities.invokeAndWait {
                desk=Desk(store,store.list(),Settings()) {}
                desk.open(source.id)
                desk.toggleReading()
                assertTrue(QUEUE in desk.doc!!.tags)
                desk.pinResponse(desk.doc!!,setOf(first.id),note)
                fun checkPin() {
                    if (desk.doc?.strokes?.first()?.link != null) desk.afterSave { persisted.countDown() }
                    else once(50,::checkPin)
                }
                checkPin()
            }
            assertTrue(persisted.await(12,TimeUnit.SECONDS))
            val d = assertNotNull(store.get(source.id))
            assertEquals("folio://doc/${note.id}",d.strokes.first().link)
            assertEquals(note,store.get(note.id))
            store.protectProject(d.project)
            val forced = CountDownLatch(1)
            SwingUtilities.invokeAndWait {
                desk.change(d.copy(title="Still private",localOnly=false))
                desk.afterSave { forced.countDown() }
            }
            assertTrue(forced.await(10,TimeUnit.SECONDS))
            SwingUtilities.invokeAndWait {
                try { assertTrue(desk.doc!!.localOnly) }
                finally { desk.close { closed.countDown() } }
            }
            assertTrue(closed.await(10,TimeUnit.SECONDS))
            Store(dir).use {
                val reopened=assertNotNull(it.get(source.id))
                assertTrue(reopened.localOnly)
                assertTrue(QUEUE in reopened.tags)
                assertTrue(it.inventory().isEmpty())
                assertEquals(first.samples,reopened.strokes.first().samples)
            }
        } finally { dir.deleteRecursively() }
    }
}
