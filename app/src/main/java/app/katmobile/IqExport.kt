package app.katmobile

import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

enum class RecordingFormat(val label: String, private val output: IqFormat?) {
    ORIGINAL("Original (.cs8 HackRF / .cu8 RTL-SDR)", null),
    C16("Signed 16-bit (.c16)", IqFormat.CS16),
    CF32("32-bit float (.cf32)", IqFormat.CF32);

    fun resolve(native: IqFormat) = output ?: native
}

/** USB delivers interleaved 8-bit components. Keep writes pair-aligned even across odd USB reads. */
internal class UsbIqWriter(source: IqFormat, val format: IqFormat) {
    private val width = format.bytesPerPair / 2
    private val output = ByteBuffer.allocate(32768 * width).order(ByteOrder.LITTLE_ENDIAN)
    private var pending = -1
    private val codes = IntArray(256) { i ->
        val sample = if (source == IqFormat.CU8) (i - 127.5) / 128.0 else i.toByte() / 128.0
        when (format) {
            IqFormat.CS16 -> (sample * 32768).toInt()
            IqFormat.CF32 -> sample.toFloat().toRawBits()
            else -> i
        }
    }

    fun outputBytes(count: Int): Long = ((count.toLong() + if (pending >= 0) 1 else 0) / 2) * format.bytesPerPair

    fun write(bytes: ByteArray, count: Int, stream: OutputStream) {
        if (count == 0) return
        val paired = pending >= 0
        val end = count - ((count + if (paired) 1 else 0) % 2)
        if (width == 1) {
            if (paired) stream.write(pending)
            stream.write(bytes, 0, end)
        } else {
            var index = if (paired) -1 else 0
            while (index < end) {
                output.clear()
                val limit = minOf(end, index + output.capacity() / width)
                while (index < limit) {
                    val value = codes[if (index < 0) pending else bytes[index].toInt() and 255]
                    if (width == 2) output.putShort(value.toShort()) else output.putInt(value)
                    index++
                }
                stream.write(output.array(), 0, output.position())
            }
        }
        pending = if (end < count) bytes[end].toInt() and 255 else -1
    }
}

internal fun ByteBuffer.iqComponent(format: IqFormat): Double = when (format) {
    IqFormat.CS8 -> get() / 128.0
    IqFormat.CU8 -> ((get().toInt() and 255) - 127.5) / 128.0
    IqFormat.CS16 -> short / 32768.0
    IqFormat.CF32 -> float.let { if (it.isFinite()) it.toDouble() else 0.0 }
}

internal fun InputStream.exportIq(source: IqFormat, target: IqFormat, output: OutputStream, checkActive: () -> Unit = {}) {
    val converted = if (source == target) null else ByteBuffer.allocate(16384 * target.bytesPerPair).order(ByteOrder.LITTLE_ENDIAN)
    readIqBlocks(source) { bytes, length ->
        checkActive()
        if (converted == null) {
            output.write(bytes, 0, length)
        } else {
            val input = ByteBuffer.wrap(bytes, 0, length).order(ByteOrder.LITTLE_ENDIAN)
            converted.clear()
            while (input.hasRemaining()) {
                val sample = input.iqComponent(source)
                when (target) {
                    IqFormat.CS16 -> converted.putShort((sample.coerceIn(-1.0, 1.0) * 32768).roundToInt().coerceIn(-32768, 32767).toShort())
                    IqFormat.CF32 -> converted.putFloat(sample.toFloat())
                    else -> error("Unsupported IQ export format")
                }
            }
            output.write(converted.array(), 0, converted.position())
        }
    }
}
