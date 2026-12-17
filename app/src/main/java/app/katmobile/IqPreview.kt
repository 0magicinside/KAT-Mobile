package app.katmobile

import android.content.Context
import androidx.core.content.edit
import java.io.File
import java.io.RandomAccessFile
import java.util.Locale
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal fun iqTime(sample: Long, rate: Int): String {
    val ms = sample / rate * 1000 + sample % rate * 1000 / rate
    return String.format(Locale.US, "%02d:%02d.%03d", ms/60000, ms/1000%60, ms%1000)
}

internal fun iqViewport(position: Long, total: Long, zoom: Int): LongRange {
    val span = (total / zoom).coerceAtLeast(1)
    val start = (position - span/2).coerceIn(0, total-span)
    return start..start+span
}

internal fun iqMarks(context: Context) = context.getSharedPreferences("iq_cues", Context.MODE_PRIVATE)
internal fun readMarks(context: Context, name: String) =
    iqMarks(context).getStringSet(name, emptySet()).orEmpty().mapNotNull { it.toLongOrNull() }.sorted()
internal fun writeMarks(context: Context, name: String, samples: List<Long>) {
    iqMarks(context).edit { putStringSet(name, samples.map { it.toString() }.toSet()) }
}

internal data class IqFrame(val trace: List<Float>, val rows: List<List<Float>>, val cursor: Int, val firstSample: Long, val step: Long)

// Sparse preview, never a full decode. Keep only the visible time slices and reuse them while playing.
internal class IqPreview(private val file: File, private val format: IqFormat, val rate: Int) {
    private val width = format.bytesPerPair
    val total = file.length() / width
    private val buffer = ByteArray(1024 * width)
    private val cache = object : LinkedHashMap<Long, List<Float>>(64, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, List<Float>>?) = size > 96
    }
    init {
        require(rate > 0 && total > 0 && file.length() % width == 0L) { "Empty or incomplete IQ recording" }
    }

    @Synchronized private fun spectrum(input: RandomAccessFile, sample: Long): List<Float> {
        val start = (sample - 512).coerceIn(0, (total - 1024).coerceAtLeast(0))
        return cache.getOrPut(start) {
            input.seek(start * width)
            if (total < 1024) buffer.fill(if (format == IqFormat.CU8) 127 else 0)
            input.readFully(buffer, 0, minOf(total, 1024).toInt() * width)
            Spectrum.fft(buffer, buffer.size, format)
        }
    }

    // Sample a fixed time grid so adjacent frames reuse FFTs during playback.
    suspend fun density(position: Long, seconds: Int, resetAt: Long): IqDensity =
        RandomAccessFile(file, "r").use { input ->
            require(seconds in 1..10)
            val last = position.coerceIn(0,total-1)
            val span = minOf(seconds * rate.toLong(), total)
            val first = maxOf(0, last-span+1, if (resetAt <= last) resetAt else 0)
            val density = IqDensity(first,last)
            val step = maxOf(1024L, (span+63)/64)
            var sample = last / step * step
            if (sample < first) sample = last
            while (sample >= first) {
                currentCoroutineContext().ensureActive()
                density.add(spectrum(input,sample))
                sample -= step
            }
            density
        }

    suspend fun frame(position: Long, zoom: Int): IqFrame = RandomAccessFile(file, "r").use { input ->
        val step = (minOf(total, rate * 4L) / (40 * zoom)).coerceAtLeast(1)
        val point = position.coerceIn(0,total - 1) / step
        val first = (point - 30).coerceIn(0, ((total - 1) / step - 39).coerceAtLeast(0))
        val rows = List(40) { i ->
            currentCoroutineContext().ensureActive()
            spectrum(input, minOf((first + i) * step, total - 1))
        }
        IqFrame(spectrum(input, position), rows, (point-first).toInt(), first*step, step)
    }
}
