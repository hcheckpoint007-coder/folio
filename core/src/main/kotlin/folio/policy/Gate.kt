package folio.policy

/**
 * The one rule every outgoing AI operation passes, at the last moment before it leaves, again before its answer is taken, and again before anything it
 * produced is put into a note. It knows nothing about screens: a hidden button proves nothing, so the decision is made here from what the operation says
 * it is and from the state of the app at that moment.
 *
 * An operation describes itself completely ([Outbound]); the app describes the moment ([Moment]). The verdict is pure: the same two always give the same
 * answer, so it can be tested over every combination.
 */
enum class Purpose(val external: Boolean, val needsCredential: Boolean, val carriesContent: Boolean) {
    INFERENCE(true, true, true),
    WEB_SEARCH(true, true, true),
    DISCOVERY(true, true, false),
    CONNECTION_TEST(true, true, false),
    AUTHENTICATION(true, false, false),
    EMBEDDING(true, true, true),
    OCR_UPLOAD(true, true, true),
    IMAGE_UNDERSTANDING(true, true, true),
    /** To the person's own paired Mac. Not a provider; the Mac may pass it on, which is why its cost is declared. */
    PAIRED_INFERENCE(false, false, true),
}

/** Where the operation runs from. Practice never reaches anything outside the device. */
enum class Context { PRODUCTION, PRACTICE }

/** The most an operation can cost beyond what the person already pays. Unknown is treated as billable. */
enum class MaxCost { NONE, INCLUDED, PAID, UNKNOWN }

/** When the rule is asked: before sending, before taking the answer, before putting a result into a note. */
enum class Stage { DISPATCH, ACCEPT, APPLY }

/** Tools that are charged even when the model itself is free. */
val PAID_TOOLS = setOf("web_search")

data class Outbound(
    val purpose: Purpose,
    /** The library (vault) it was made in. */ val vault: String,
    val context: Context,
    val document: String? = null,
    /** Which strokes or which words it is about, as a fingerprint. */ val selection: String? = null,
    /** What those strokes or words said when it was made, as a fingerprint. */ val revision: String? = null,
    /** The account, as an opaque fingerprint; never a token. */ val account: String? = null,
    val provider: String,
    val model: String? = null,
    /** The host it goes to. */ val destination: String,
    val tools: Set<String> = emptySet(),
    val maxCost: MaxCost,
    val privacyGeneration: Long,
    val authorizationGeneration: Long,
    /** Set when this replaces another request that failed. A fallback may never cost more than nothing. */ val fallbackFrom: String? = null,
)

/** The state of the app at the moment of asking, read fresh each time. */
data class Moment(
    val vault: String,
    val context: Context,
    /** Generated answers exist in this build at all. */ val aiEnabled: Boolean,
    /** "No provider API calls" is off. */ val externalProviders: Boolean,
    val neverSpend: Boolean,
    val credentialValid: Boolean,
    val online: Boolean,
    val privacyGeneration: Long,
    val authorizationGeneration: Long,
    /** The document is private (never sent) now. */ val documentPrivate: Boolean = false,
    /** The document still exists and is not in the Trash. */ val documentPresent: Boolean = true,
    /** The selection's fingerprint now, or null where the operation has none. */ val selectionNow: String? = null,
    /** What the selection says now, or null where the operation has none. */ val revisionNow: String? = null,
)

enum class Reason(val says: String) {
    PRACTICE("Practice never contacts any service."),
    VAULT("This was made in another library."),
    AI_OFF("This version of Folio has no generated answers."),
    EXTERNAL_OFF("Folio is set never to contact AI services."),
    SPEND("This may cost money, and Never spend additional money is on."),
    UNKNOWN_COST("Its cost is not known, so it counts as billable, and Never spend additional money is on."),
    FALLBACK("Folio never switches to another route that may cost money by itself."),
    CREDENTIAL("The sign-in is missing or has ended."),
    OFFLINE("Offline."),
    REVOKED("Permission changed since this began."),
    PRIVATE("The note became private since this began."),
    GONE("The note is gone or in the Trash."),
    STALE_SELECTION("What you asked about has changed. Select it again."),
    STALE_REVISION("What you asked about has changed. Select it again."),
}

sealed class Verdict {
    object Allow : Verdict() { override fun toString() = "Allow" }
    data class Deny(val reason: Reason) : Verdict()
    val allowed get() = this === Allow
}

object Gate {
    /** The cost an operation must be treated as having: unknown counts as billable, and a charged tool makes it paid. */
    fun effectiveCost(o: Outbound): MaxCost = if (o.tools.any { it in PAID_TOOLS } && (o.maxCost == MaxCost.NONE || o.maxCost == MaxCost.INCLUDED)) MaxCost.PAID else o.maxCost

    fun decide(o: Outbound, now: Moment, stage: Stage = Stage.DISPATCH): Verdict {
        fun no(r: Reason) = Verdict.Deny(r)
        // Where it comes from.
        if (o.context == Context.PRACTICE || now.context == Context.PRACTICE) return no(Reason.PRACTICE)
        if (o.vault != now.vault) return no(Reason.VAULT)
        // Whether anything of the kind may happen at all, now.
        if (!now.aiEnabled && o.purpose != Purpose.AUTHENTICATION) return no(Reason.AI_OFF)
        if (o.purpose.external && !now.externalProviders) return no(Reason.EXTERNAL_OFF)
        if (o.authorizationGeneration != now.authorizationGeneration) return no(Reason.REVOKED)
        if (o.privacyGeneration != now.privacyGeneration) return no(Reason.PRIVATE)
        // Whether what it is about is still what it was.
        if (o.document != null) {
            if (!now.documentPresent) return no(Reason.GONE)
            if (now.documentPrivate && (o.purpose.carriesContent || stage != Stage.DISPATCH)) return no(Reason.PRIVATE)
        }
        if (o.selection != null && now.selectionNow != o.selection) return no(Reason.STALE_SELECTION)
        if (o.revision != null && now.revisionNow != o.revision) return no(Reason.STALE_REVISION)
        // Money: decided before sending. Once sent, what it cost has happened; taking the answer costs nothing more.
        if (stage == Stage.DISPATCH) {
            val cost = effectiveCost(o)
            if (o.fallbackFrom != null && cost != MaxCost.NONE) return no(Reason.FALLBACK)
            if (now.neverSpend && cost == MaxCost.PAID) return no(Reason.SPEND)
            if (now.neverSpend && cost == MaxCost.UNKNOWN) return no(Reason.UNKNOWN_COST)
            if (o.purpose.needsCredential && !now.credentialValid) return no(Reason.CREDENTIAL)
            if (!now.online && o.purpose != Purpose.PAIRED_INFERENCE) return no(Reason.OFFLINE)
        }
        return Verdict.Allow
    }
}
