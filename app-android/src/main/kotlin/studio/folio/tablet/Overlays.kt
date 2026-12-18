package studio.folio.tablet

/** Where a transient overlay on the page starts: below the window's floating top bar, never over it. */
internal fun MainActivity.belowTopBar(): Int {
    if (!pageReady) return dp(72)
    val a = IntArray(2).also(bar::getLocationInWindow)
    val p = IntArray(2).also(panel::getLocationInWindow)
    return maxOf(dp(12), a[1] - p[1] + bar.height + dp(8))
}
