package studio.folio.tablet

import android.view.View
import android.widget.LinearLayout
import androidx.core.content.edit
import folio.*
import folio.assistant.Outside
import folio.assistant.Packet

private const val OUTSIDE = "ai.outside"

/**
 * On a new install Folio contacts no AI service. Someone who had used one before this version keeps it: a list of models
 * is only ever saved after a service has answered. This is decided once and written down, so nothing a person taps later,
 * such as a preferred provider, can be mistaken for permission.
 */
internal fun MainActivity.readOutside() {
    // The switch is one for the whole app. Practice never sets it, either way: it has no AI of its own and must not change the library's.
    if (this is PracticeActivity) return
    // A missing, damaged or carried-over switch means no provider calls. Nothing is inferred from earlier use: the person allows it once, in words.
    val raw = runCatching { prefs.all[OUTSIDE] }.getOrNull()
    if (raw !is Boolean) prefs.edit { putBoolean(OUTSIDE, false) }
    val was = Outside.allowed
    Outside.allowed = Reports.mayGenerate && folio.policy.Flags.outside(raw)
    if (was != Outside.allowed) folio.policy.Generations.authorizationChanged()
}

internal fun MainActivity.allowOutside(done: () -> Unit) {
    if (this is PracticeActivity) return notice("Practice never contacts AI services. Leave Learn Folio and use Settings › AI connections.")
    if (Outside.allowed) return done()
    if (!Reports.mayGenerate) return notice("This version of Folio has no generated answers.")
    dialog("Let Folio contact AI services?", label("Folio would then send what you choose, when you press Send, to the account you connect. Usage limits or charges of that account can apply. Nothing is sent in the background, and private notes are never included.\n\nYou can turn this off again in Settings.", 15, colors.ink), "Allow") {
        prefs.edit { putBoolean(OUTSIDE, true) }; Outside.allowed = true; folio.policy.Generations.authorizationChanged(); done()
    }
}

internal fun MainActivity.outsideSettings() {
    val box = column()
    box.mount(label(if (Outside.allowed) "Folio may contact the accounts you connect, only when you press Send, Sign in or Check access." else "Folio contacts no AI service: no requests, no sign-in refreshes, no model lists. Linking, comparing and testing ideas work without it.", 15, colors.ink), FILL)
    val toggle = switch("Never contact AI services", !Outside.allowed)
    box.mount(toggle, FILL)
    val popup = dialog("Privacy", box)
    toggle.setOnCheckedChangeListener { _, strict ->
        popup.dismiss()
        if (this is PracticeActivity) return@setOnCheckedChangeListener notice("Practice never contacts AI services. This is set for your library in its own Settings.")
        if (strict) { directAI.cancel(); prefs.edit { putBoolean(OUTSIDE, false) }; Outside.allowed = false; folio.policy.Generations.authorizationChanged(); outsideSettings() } else { allowOutside { outsideSettings() } }
    }
}

/** What each paragraph of an answer rests on. It becomes a note only when asked to, marked as generated. */
internal fun MainActivity.checkReply(box: LinearLayout, packet: Packet, words: String, title: String, source: Doc, close: () -> Unit) {
    box.removeAllViews()
    for (p in packet.check(words)) {
        box.mount(label(p.text, 15, colors.ink, true).apply { setTextIsSelectable(true); setPadding(0, dp(12), 0, dp(2)) }, FILL)
        box.mount(label(p.note, 13, if (p.trouble) colors.danger else colors.soft), FILL)
    }
    box.mount(View(this), 1, dp(10))
    box.mount(primary("Keep as a note") { close(); create(packet.note(words, title, source.project, source.localOnly, "Folio")) }, FILL)
}
