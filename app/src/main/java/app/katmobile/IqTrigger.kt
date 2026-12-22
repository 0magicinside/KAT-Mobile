package app.katmobile

/** Circular history of native USB bytes; at most 16 MiB, regardless of the output format. */
internal class IqHistory(val capacity: Int) {
    private val data = ByteArray(capacity)
    var size = 0
        private set
    private var next = 0
    private var odd = false
    fun clear() { size = 0; next = 0; odd = false }
    fun append(bytes: ByteArray, count: Int) {
        if (capacity == 0) return
        odd = odd xor (count % 2 != 0)
        val n = minOf(count, capacity)
        val first = minOf(capacity - next, n)
        bytes.copyInto(data, next, count - n, count - n + first)
        bytes.copyInto(data, 0, count - n + first, count)
        next = (next + n) % capacity
        size = minOf(capacity, size + count)
    }
    /** What is held, whole pairs only: what a recording started now begins with. */
    val aligned get() = size - if (odd && size == capacity) 1 else 0
    fun replay(write: (ByteArray, Int) -> Unit) = tail(aligned, aligned, write)
    /** [count] bytes to [write], beginning [back] bytes before the newest. */
    fun tail(back: Int, count: Int, write: (ByteArray, Int) -> Unit) {
        require(count in 0..back && back <= size)
        if (count == 0) return
        var pos = (capacity + next - back) % capacity
        var remaining = count
        val scratch = ByteArray(minOf(32768, remaining))
        while (remaining > 0) {
            val n = minOf(remaining, capacity - pos, scratch.size)
            data.copyInto(scratch, 0, pos, pos + n)
            write(scratch, n)
            pos = (pos + n) % capacity
            remaining -= n
        }
    }
}

/**
 * A recording's bytes in the order they were heard: the pre-roll first, a few USB reads' worth with each
 * read, then the reads themselves. Written at once (16 MiB, twice or four times that as C16 or CF32), it held
 * up the receive thread for longer than the queued USB reads last at 8 MS/s and more, and the recording had a
 * gap right after the burst that started it.
 */
internal class PreRoll(private val history: IqHistory, private val write: (ByteArray, Int) -> Unit) {
    /** Bytes of the history not written yet. */
    var owed = history.aligned
        private set
    /** A read of [n] bytes: recorded, and in the history. */
    fun read(bytes: ByteArray, n: Int) {
        if (owed > 3 * n) {
            val part = minOf(owed, 4 * n)
            history.tail(owed, part, write)
            history.append(bytes, n)
            owed += n - part
        } else {
            finish()
            write(bytes, n)
            history.append(bytes, n)
        }
    }
    /** The rest of it, before the recording ends. */
    fun finish() {
        val rest = owed
        owed = 0
        history.tail(rest, rest, write)
    }
}

internal fun preRollBytes(seconds: Int, rate: Int) = minOf(seconds * 2L * rate, 16L * 1024 * 1024).toInt()

internal class IqQuietTimer(private val quietBytes: Long) {
    private var elapsed = 0L
    fun update(strong: Boolean, count: Int): Boolean {
        elapsed = if (strong) 0L else minOf(quietBytes, elapsed + count)
        return elapsed >= quietBytes
    }
}

/** Peak of 64-pair RMS windows, normalized to complex full scale. */
internal fun iqPeakDb(bytes: ByteArray, length: Int, unsigned: Boolean): Double {
    var i = 0
    var peak = 0.0
    while (i + 1 < length) {
        val end = minOf(i + 128, length and -2)
        val count = end - i
        var sum = 0L
        while (i < end) {
            val x = if (unsigned) (bytes[i].toInt() and 255) * 2 - 255 else bytes[i].toInt() * 2
            sum += x * x
            i++
        }
        peak = maxOf(peak, sum.toDouble() / count)
    }
    return 10 * kotlin.math.log10(maxOf(1e-12, peak / 65536))
}
