package app.katmobile

internal fun String?.savedMode() = this?.takeIf { it in sdrModes }
internal fun pathLabel(mode: String?, path: String): String =
    mode.savedMode()?.let { "$it → $path" } ?: path

internal val Capture.rxLabel get() = pathLabel(rxMode, modulation)
internal fun Capture.sameReceptionAs(other: Capture, key: String) =
    frequency == other.frequency && modulation == other.modulation && rxMode == other.rxMode &&
        source == other.source && identity == key

internal val sdrModes = listOf("AUTO", "AM", "FM")

data class ModulationCounts(val am: Int = 0, val fm: Int = 0) {
    fun add(mode: String) = when (mode) {
        "AM" -> copy(am = am + 1)
        "FM" -> copy(fm = fm + 1)
        else -> this
    }
}

// The core emits the two paths adjacent to one another for each burst. Never
// compare across calls, channels or retunes. A fingerprint hash alone cannot
// prove equality and the archive has its own policy for repeated presses.
internal inline fun routeBursts(
    bursts: List<RxBurst>, mode: String, emit: (Capture) -> Unit,
    decode: (RxBurst) -> Capture?
) {
    var previous: RxBurst? = null
    var first: Capture? = null
    for (b in bursts) {
        if (b.modulation != "AM" && b.modulation != "FM") continue
        if (mode != "AUTO" && mode != b.modulation) continue
        val hit = decode(b) ?: continue
        val last = previous
        val other = first
        if (mode == "AUTO" && last != null && other != null &&
            b.start_sample < b.end_sample && b.start_sample == last.start_sample &&
            b.end_sample == last.end_sample && b.modulation != last.modulation &&
            hit.protocol == other.protocol && hit.frequency == other.frequency &&
            (if (hit.decode.isNotBlank() || other.decode.isNotBlank())
                hit.decode == other.decode && hit.identity == other.identity
             else b.pulses.contentEquals(last.pulses))) continue
        emit(hit)
        previous = b
        first = hit
    }
}
