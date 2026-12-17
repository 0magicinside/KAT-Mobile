package app.katmobile

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlin.math.abs

@Composable internal fun LabPresets(fine: Boolean = false, select: (String) -> Unit) {
    val presets = if (fine) listOf("433.92", "868.3", "315", "433.42", "868.95", "915")
        else listOf("97.5", "101.2", "88.5", "104.4", "433.92", "868.3")
    Column {
        presets.chunked(3).forEach { group ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                group.forEach { value -> AssistChip(onClick = { select(value) },
                    modifier = Modifier.weight(1f), label = { Text(value) }) }
            }
        }
    }
}

internal fun knownProtocol(decoded: String) = decoded.split(" + ").map { it.trim() }
    .firstOrNull { it.isNotBlank() && !it.equals("Unknown", true) }

internal fun protocolFamily(name: String?): String? = when (name) {
    "Princeton", "EV1527", "Princeton / EV1527" -> "Princeton / EV1527"
    else -> name
}

internal fun FinePoint.matchesProtocol(selected: String?) =
    selected == null || protocolFamily(protocol) == selected

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun ProtocolTabs(names: List<String>, selected: String?, choose: (String?) -> Unit) {
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        FilterChip(selected == null, { choose(null) }, { Text("All") })
        names.distinct().forEach { name ->
            FilterChip(selected == name, { choose(name) }, { Text(name) })
        }
    }
}

internal data class FineMatch(val protocol: String, val first: TuneSample, val second: TuneSample) {
    val sample get() = tuneSummary(listOf(first, second))
}

// Align FFT readings to the decoder's IQ interval, excluding energy outside that packet.
internal class FineDecoder(private val hz: Long, private val center: Long, private val target: String? = null) : AutoCloseable {
    private var handle = 0L
    private var origin = 0L
    private var recognizer = ProtocolRecognizer()
    private val samples = ArrayDeque<Pair<Long, TuneSample>>()
    private var pending: FineMatch? = null

    fun frame(at: Long, sample: TuneSample) {
        samples.addLast(at to sample)
        while (samples.size > 2048) samples.removeFirst()
    }

    fun process(bytes: ByteArray, length: Int, start: Long) {
        if (handle == 0L) {
            check(NativeDecoder.available) { "KAT decoder unavailable" }
            NativeDecoder.reset()
            origin = start
            handle = NativeRx.create(8_000_000, hz, (hz - center).toDouble())
        }
        val output = StateFormat.gson.fromJson(NativeRx.process(handle, bytes, length, false), RxOutput::class.java)
        for (b in output.bursts) {
            if (b.pulses.size !in 8..32768 || b.pulses.any { it == 0 || it == Int.MIN_VALUE }) continue
            val pulses = b.pulses.map { Pulse(it > 0, abs(it)) }
            val rec = recognizer.identify(pulses, b.modulation, hz, receiverPath = true) ?: continue
            val name = if (target == null) knownProtocol(rec.name) ?: continue
                else rec.name.split(" + ").firstOrNull { protocolFamily(it) == target } ?: continue
            val packet = samples.filter { it.first in (origin + b.start_sample) until (origin + b.end_sample) }.map { it.second }
            if (packet.any { !it.safe }) continue
            val peaks = packet.filter { it.usable }.sortedByDescending { it.level }.take(8)
            if (peaks.size < 4) continue
            // Split interleaved peaks so a sparse sensor can be measured in one transmission.
            pending = FineMatch(name, tuneSummary(peaks.filterIndexed { i, _ -> i % 2 == 0 }),
                tuneSummary(peaks.filterIndexed { i, _ -> i % 2 == 1 }))
        }
    }

    fun take() = pending.also { pending = null }
    override fun close() {
        if (handle != 0L) NativeRx.close(handle)
        handle = 0L
        pending = null
        samples.clear()
        recognizer = ProtocolRecognizer()
    }
}
