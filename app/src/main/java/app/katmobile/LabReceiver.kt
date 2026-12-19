package app.katmobile

import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.*

internal object LabReceiver {
    val active = AtomicBoolean()
    private class Complete(val result: LabReading) : RuntimeException()

    private fun receive(manager: UsbManager, device: UsbDevice, hz: Long, gain: LabGain,
                        duration: Int, job: Job, update: (LabReading) -> Unit): LabReading {
        job.ensureActive()
        val meter = LabMeter(hz, gain)
        val settings = RadioSettings(frequency = hz, sampleRate = 8_000_000,
            bandwidth = 3_500_000, lna = gain.lna, vga = gain.vga, amp = false)
        return HackRfUsb(manager, device).use { radio ->
            radio.configure(settings, meter.center)
            // Work in bytes, independent of the Android USB queue size. Sample ~30 frames/s.
            var received = -8_000_000
            var next = 0
            var ticks = 0
            try {
                radio.read(false) { bytes, length, _ ->
                    job.ensureActive()
                    if (received >= next && length >= 8192) {
                        meter.frame(bytes)
                        next += 524288
                    }
                    received += length
                    if (received >= (ticks + 1) * 16_000_000) {
                        val reading = meter.tick()
                        update(reading)
                        if (++ticks == duration) throw Complete(reading)
                    }
                }
                error("Receiver stopped")
            } catch (done: Complete) { done.result }
        }
    }

    suspend fun measure(manager: UsbManager, device: UsbDevice, bands: List<Long>,
                        gains: List<LabGain>?, duration: Int,
                        update: (String, LabReading?) -> Unit): List<LabReading> = withContext(Dispatchers.IO) {
        check(active.compareAndSet(false, true)) { "RF Lab is already running" }
        try {
            check(!Hub.status.value.running && !Hub.status.value.transmitting && !Hub.offlineBusy.value) {
                "Stop reception or analysis first"
            }
            val job = coroutineContext.job
            bands.mapIndexed { i, hz ->
                val title = "${i + 1}/${bands.size} · ${hz.labMHz()} MHz"
                var gain = gains?.get(i) ?: LabGain(24, 24)
                if (gains == null) {
                    for (attempt in 1..5) {
                        update("AUTO $attempt · $title · $gain", null)
                        val probe = receive(manager, device, hz, gain, 1, job) {}
                        val adjusted = gain.adjust(probe.peak)
                        if (adjusted == gain || probe.peak in 30..55) break
                        gain = adjusted
                    }
                }
                update("Locked · $title · $gain", null)
                receive(manager, device, hz, gain, duration, job) {
                    update("$title · ${it.seconds.size}/$duration s", it)
                }
            }
        } finally { active.set(false) }
    }
}
