package studio.folio.tablet

import android.view.KeyEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.TextView
import androidx.core.view.ViewCompat

// Stable resource IDs let assistive technology invoke a page command even after a redraw.
// These actions share their implementation with keyboard shortcuts and the page menu.
internal enum class PageAction(val action: Int, val caption: String) {
    READ(R.id.page_read_page, "Read page text"),
    LINKS(R.id.page_open_links, "Open linked notes"),
    SUMS(R.id.page_open_sums, "Open calculations"),
    SELECT(R.id.page_select_ink, "Select visible handwriting"),
    NEXT(R.id.page_next_page, "Next page"),
    PREVIOUS(R.id.page_prev_page, "Previous page"),
    ZOOM_IN(R.id.page_zoom_in, "Zoom in"),
    ZOOM_OUT(R.id.page_zoom_out, "Zoom out"),
    RESET(R.id.page_fit_page, "Reset zoom"),
    DOWN(R.id.page_pan_down, "Pan down"),
    UP(R.id.page_pan_up, "Pan up"),
    LEFT(R.id.page_pan_left, "Pan left"),
    RIGHT(R.id.page_pan_right, "Pan right");

    companion object {
        fun shortcut(event: KeyEvent): PageAction? {
            if (event.isCtrlPressed || event.isMetaPressed) {
                return when (event.keyCode) {
                    KeyEvent.KEYCODE_PLUS, KeyEvent.KEYCODE_EQUALS, KeyEvent.KEYCODE_NUMPAD_ADD -> ZOOM_IN
                    KeyEvent.KEYCODE_MINUS, KeyEvent.KEYCODE_NUMPAD_SUBTRACT -> ZOOM_OUT
                    KeyEvent.KEYCODE_0, KeyEvent.KEYCODE_NUMPAD_0 -> RESET
                    KeyEvent.KEYCODE_A -> SELECT
                    KeyEvent.KEYCODE_DPAD_UP -> UP
                    KeyEvent.KEYCODE_DPAD_DOWN -> DOWN
                    KeyEvent.KEYCODE_DPAD_LEFT -> LEFT
                    KeyEvent.KEYCODE_DPAD_RIGHT -> RIGHT
                    else -> null
                }
            }
            if (!event.hasNoModifiers()) return null
            return when (event.keyCode) {
                KeyEvent.KEYCODE_PAGE_UP -> PREVIOUS
                KeyEvent.KEYCODE_PAGE_DOWN -> NEXT
                else -> null
            }
        }
    }
}

internal fun MainActivity.pageMenu(view: InkPage) {
    choices("Page actions", view.commands().map { command ->
        command.caption to { view.execute(command); Unit }
    })
}

internal fun MainActivity.readPage(view: InkPage) {
    val text = label(view.readableText(), 18).apply {
        setTextIsSelectable(true)
        setLineSpacing(0f, 1.25f)
    }
    dialog("Page text", text)
}

internal fun View.buttonRole() {
    accessibilityDelegate = object : View.AccessibilityDelegate() {
        override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(host, info)
            info.className = Button::class.java.name
        }
    }
}

// Preserve the actual editable value and cursor feedback when an input has a label.
internal fun TextView.identifyField(field: View) {
    field.id = View.generateViewId()
    labelFor = field.id
    field.contentDescription = null
}

// A result or thumbnail is one button. Keep its visible text available on the
// actionable node and avoid repeating each decorative child as a separate stop.
internal fun android.view.ViewGroup.describeButton(vararg parts: String) {
    contentDescription = parts.filter { it.isNotBlank() }.joinToString(". ")
    isScreenReaderFocusable = true
    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
    for (i in 0 until childCount) getChildAt(i).importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
}

internal fun View.editFavorite(edit: () -> Unit) {
    setOnLongClickListener { edit(); true }
    ViewCompat.replaceAccessibilityAction(this,
        androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_LONG_CLICK,
        resources.getString(R.string.edit_favorite)) { _, _ -> edit(); true }
}
