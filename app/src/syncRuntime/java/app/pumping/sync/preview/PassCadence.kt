package app.pumping.sync.preview

/** How long the foreground loop waits between two passes: a second while records move, then doubling up to 20 seconds. */
internal class PassCadence {
    private var cooldown = ACTIVE_INTERVAL
    fun next(productive: Boolean): Long {
        val wait = if (productive) ACTIVE_INTERVAL else cooldown
        cooldown = if (productive) ACTIVE_INTERVAL else (cooldown * 2).coerceAtMost(IDLE_INTERVAL)
        return wait
    }
    /** Something asked for a pass before the wait was over. */
    fun woken() { cooldown = ACTIVE_INTERVAL }

    companion object {
        const val ACTIVE_INTERVAL = 1_000L
        const val IDLE_INTERVAL = 20_000L
    }
}
