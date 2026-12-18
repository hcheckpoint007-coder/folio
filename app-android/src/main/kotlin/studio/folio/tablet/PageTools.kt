package studio.folio.tablet

import android.app.AlertDialog
import androidx.core.content.edit
import android.text.InputType
import android.widget.EditText
import folio.*

internal fun MainActivity.pageNumber(hint: String, initial: String = "") = field(hint, initial).apply {
    inputType = InputType.TYPE_CLASS_NUMBER
}

internal fun EditText.pageIndex(count: Int): Int? {
    val n = text.toString().toIntOrNull()
    if (n != null && n in 1..count) return n - 1
    error = if (count == 1) "This document has only page 1" else "Enter a page from 1 to $count"
    requestFocus()
    return null
}

internal fun MainActivity.changePage(source: Doc, at: Int, operation: PageEdit, target: Int) {
    if (source !== doc) {
        notice("The document changed. Choose the page again.")
        return
    }
    val next = try {
        store.changePages(source, operation, at, target)
    } catch (_: IllegalArgumentException) {
        notice("This notebook is full. Start another notebook to add more pages or ink.")
        return
    }
    clearSelection()
    val views = PageViews.read(this)
    views.apply(this) { old ->
        when (operation) {
            PageEdit.INSERT -> if (old >= target) old+1 else old
            PageEdit.DUPLICATE -> if (old > at) old+1 else old
            PageEdit.DELETE -> when { old==at -> null; old>at -> old-1; else -> old }
            PageEdit.MOVE -> when {
                old == at -> target
                old in (at+1)..target -> old-1
                old in target until at -> old+1
                else -> old
            }
        }
    }
    edit(next, priorViews = views, targetPage = target)
}

internal fun MainActivity.arrangePage(source: Doc, at: Int) {
    fun change(operation: PageEdit, target: Int) = changePage(source, at, operation, target)
    val options = mutableListOf<Pair<String, () -> Unit>>()
    options.add("Insert before" to { change(PageEdit.INSERT, at) })
    options.add("Insert after" to { change(PageEdit.INSERT, at + 1) })
    options.add("Duplicate page" to { change(PageEdit.DUPLICATE, at + 1) })
    if (source.pages > 1) {
        options.add("Move to page…" to {
            val field = pageNumber("New page number")
            val popup = dialog("Move page ${at + 1}", field, "Move")
            popup.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val target = field.pageIndex(source.pages) ?: return@setOnClickListener
                popup.dismiss()
                if (target != at) change(PageEdit.MOVE, target)
            }
        })
        options.add("Delete page…" to {
            dialog("Delete page ${at + 1}?", label("This removes the page and its ink. Use Undo to restore it before leaving the notebook."), "Delete page") {
                change(PageEdit.DELETE, minOf(at, source.pages - 2))
            }
        })
    }
    choices("Arrange page ${at + 1}", options)
}

/** Remap only the view preferences of this notebook. Page content stays in Store. */
internal class PageViews(val docId: String, val values: Map<String,Float>) {
    fun apply(activity: MainActivity, change: ((Int) -> Int?)? = null) {
        val prefs = activity.getSharedPreferences("views", android.content.Context.MODE_PRIVATE)
        require(activity.doc.id == docId)
        val oldKeys = read(activity).values.keys
        prefs.edit {
            oldKeys.forEach { remove(it) }
            for ((key,value) in values) {
                val index = key.substringAfterLast('.').toIntOrNull() ?: continue
                val next = if (change == null) index else change(index) ?: continue
                putFloat(key.substringBeforeLast('.') + "." + next,value)
            }
        }
    }
    companion object {
        fun read(activity: MainActivity): PageViews {
            activity.sheet.remember()
            val id = activity.doc.id
            val prefs = activity.getSharedPreferences("views", android.content.Context.MODE_PRIVATE)
            val entries = mutableMapOf<String,Float>()
            for ((name,value) in prefs.all) {
                if (value is Float && (name.startsWith("z$id.") || name.startsWith("x$id.") || name.startsWith("top$id.")))
                    entries[name] = value
            }
            return PageViews(id,entries)
        }
    }
}
