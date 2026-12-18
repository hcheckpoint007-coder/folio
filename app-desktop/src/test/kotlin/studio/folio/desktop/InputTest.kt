package studio.folio.desktop

import folio.Doc
import folio.Kind
import folio.Store
import java.awt.GraphicsEnvironment
import java.awt.datatransfer.StringSelection
import java.awt.event.InputMethodEvent
import java.nio.file.Files
import java.text.AttributedString
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.swing.JTextArea
import javax.swing.SwingUtilities
import javax.swing.TransferHandler.TransferSupport
import kotlin.test.*
import org.junit.Assume.assumeFalse

class InputTest {
    @Test fun longSourceCompositionPasteSelectionAndRecovery() {
        assumeFalse(GraphicsEnvironment.isHeadless())
        val location = Files.createTempDirectory("folio-long-composition").toFile()
        try {
            val store = Store(location)
            val prefix = "One two three four five six seven eight nine ten.\n\n".repeat(5000)
            val document = Doc(kind=Kind.DRAFT, text=prefix)
            store.save(document)
            val closed = CountDownLatch(1)
            val word = "తెలుగు"
            val pasted = "\n\n```kotlin\nval result = 6.0 / 4\n```\n\n\$x^2\$"
            SwingUtilities.invokeAndWait {
                val desk = Desk(store, listOf(document), Settings()) {}
                try {
                    desk.open(document.id)
                    val editor = assertNotNull(desk.editor)
                    val field = assertIs<JTextArea>(editor.source)
                    field.caretPosition = field.document.length
                    fun compose(text: String, count: Int) {
                        field.dispatchEvent(InputMethodEvent(field, InputMethodEvent.INPUT_METHOD_TEXT_CHANGED,
                            AttributedString(text).iterator, count, null, null))
                    }
                    compose("తె", 0)
                    compose(word, word.length)
                    assertEquals(prefix.length + word.length, field.document.length)
                    field.caretPosition = field.document.length
                    assertTrue(field.transferHandler.importData(TransferSupport(field, StringSelection(pasted))))
                    assertTrue(field.text.endsWith(word + pasted))
                    editor.undo()
                    assertTrue(field.text.endsWith(word))
                    editor.undo(true)
                    field.caretPosition = prefix.length
                    field.moveCaretPosition(prefix.length + word.length)
                    assertEquals(word, field.selectedText)
                } finally { desk.close { closed.countDown() } }
            }
            assertTrue(closed.await(20, TimeUnit.SECONDS))
            Store(location).use { assertTrue(it.get(document.id)?.text == prefix + word + pasted) }
        } finally { location.deleteRecursively() }
    }
}
