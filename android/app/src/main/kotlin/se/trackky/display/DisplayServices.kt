package se.trackky.display

/**
 * What the Display settings tab works with. Later display settings (a currency, say) get their store here too.
 * [phoneIs24] reads Android's "Use 24-hour format" switch; [onChanged] redraws widgets, tiles and the lock screen.
 */
class DisplayServices(
    val timeFormats: TimeFormatStore,
    val phoneIs24: () -> Boolean,
    val onChanged: () -> Unit = {},
)
