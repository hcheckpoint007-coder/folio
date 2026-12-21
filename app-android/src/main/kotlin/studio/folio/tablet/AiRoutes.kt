package studio.folio.tablet

/**
 * Where an answer comes from and what it can cost beyond what the person already pays, said plainly. OpenRouter is a separate account with its own billing:
 * its sign-in, models and balance never stand for Claude or Gemini. Under "Never spend additional money" only a route that certainly costs nothing extra is
 * offered; a route whose cover cannot be confirmed is kept back, however likely the cover is.
 */
internal enum class RouteCost(val says: String) {
    /** Counted against a plan the person already pays for; nothing is billed separately. */
    COVERED("Included in your plan’s limits · nothing billed separately"),
    FREE("Free allowance · no charge"),
    SEPARATE("Separate billing required"),
    /** Included credits may cover it, but Folio cannot confirm that no charge follows. */
    UNKNOWN("RouteCost not confirmed · may be billed"),
}

internal object AiRoutes {
    /** What one choice can cost. A ChatGPT plan sign-in counts toward the plan; an OpenRouter model listed at zero is free; any other OpenRouter model is billed there. */
    fun cost(c: AiChoice, planSignIn: Boolean): RouteCost = when {
        c.provider == AiProvider.CHATGPT && planSignIn -> RouteCost.COVERED
        c.provider == AiProvider.ROUTER && c.price?.let { zero(it.input) && zero(it.output) && zero(it.request) } == true -> RouteCost.FREE
        c.provider == AiProvider.ROUTER -> RouteCost.SEPARATE
        else -> RouteCost.UNKNOWN
    }
    private fun zero(v: String) = v.toBigDecimalOrNull()?.signum() == 0
    fun spendsNothing(cost: RouteCost) = cost == RouteCost.COVERED || cost == RouteCost.FREE

    /** Whose model a route through OpenRouter reaches, by the maker named at the start of its id. */
    fun maker(model: String): String? = when (model.substringBefore('/').lowercase()) {
        "anthropic" -> "Claude"; "google" -> "Gemini"; "openai" -> "ChatGPT"; else -> null
    }

    /**
     * OpenRouter refused for want of funds. Said only as far as it is known: that nothing reached the maker is said only when OpenRouter refused before any
     * answer began; otherwise Folio says it could not confirm. Payment is never the only way on.
     */
    fun funding(model: String?, reached: Reached): String {
        val maker = model?.let(::maker)
        val first = "You signed in to OpenRouter. It bills separately from ${if (maker != null) "your $maker subscription" else "any subscription you have"}."
        val proven = reached == Reached.NOT_SENT || reached == Reached.REFUSED
        return if (proven) "$first No request was sent to ${maker ?: "the model"}." else "$first We couldn't confirm whether the request completed."
    }
    /** The ways on after a funding refusal. None of them is a purchase. */
    fun fundingWays(model: String?): List<String> = listOfNotNull(model?.let(::maker)?.takeIf { it != "ChatGPT" }?.let { "Check direct $it access" }, "Check included benefits", "Use an eligible free model", "Continue offline")

    /** What a provider card says about included benefits, from the providers' own pages as read on 2026-12-21. Nothing here is assumed for a given account. */
    fun benefits(p: AiProvider): String = when (p) {
        AiProvider.CLAUDE -> "Claude Max, Ultra and Team include monthly API credits for the Console organization you link in Claude’s settings. They are used by API keys in that organization, not by apps billed through linked billing, and they do not roll over. Folio cannot see whether your key is in that organization or how much is left, so it cannot confirm a request is free."
        AiProvider.GEMINI -> "Google AI Pro and Ultra include monthly developer credits for the Gemini API once claimed in the Google Developer Program. They are applied to a Cloud Billing account, which needs a payment method, so charges beyond the credits are possible. Some models have a free tier, whose content Google may use to improve its products. Signing in with Google proves neither access nor cover."
        AiProvider.CHATGPT -> "Signing in with a ChatGPT plan counts questions toward that plan’s limits. Nothing is billed separately."
        AiProvider.ROUTER -> "OpenRouter is a separate account with its own prepaid credits. Free models have a daily limit; other models are charged to that account, never to a Claude or Gemini subscription."
    }
}
