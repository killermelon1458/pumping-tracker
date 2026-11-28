package app.pumping.data

/** Separate persisted generations; feeding actions never consume a pumping generation. */
data class FeedingAlarmState(
    val enabled: Boolean=false,
    val automatic: Boolean=false,
    val due: Long=0,
    val token: String="",
    val basis: String="",
    val snoozeAt: Long=0,
    val snoozeToken: String="",
    val visibleToken: String="",
)
