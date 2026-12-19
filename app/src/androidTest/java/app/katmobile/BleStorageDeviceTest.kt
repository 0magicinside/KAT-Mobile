package app.katmobile

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import androidx.test.platform.app.InstrumentationRegistry
import io.kat.pocket.BleLink
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class BleStorageDeviceTest {
    @SuppressLint("MissingPermission")
    @Test fun openRawFromPairedFlipper() {
        val path=InstrumentationRegistry.getArguments().getString("rawPath").orEmpty()
        assumeTrue(path.startsWith("/ext/") && path.endsWith(".sub"))
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val device=context.getSystemService(BluetoothManager::class.java).adapter.bondedDevices.single{it.name.orEmpty().contains("Flipper",true)}
        val link=BleLink(context)
        try {
            link.open(device)
            assertTrue(BleFiles.list(link,path.substringBeforeLast('/')).any{it.name==path.substringAfterLast('/')})
            val capture=BleFiles.read(link,path)
            assertTrue(capture.pulses.isNotEmpty())
            InstrumentationRegistry.getArguments().getString("pulseHash")?.let{expected->
                val samples=capture.pulses.joinToString(","){(if(it.level)it.duration_us else -it.duration_us).toString()}
                val actual=java.security.MessageDigest.getInstance("SHA-256").digest(samples.toByteArray()).joinToString(""){"%02x".format(it)}
                assertEquals(expected,actual)
            }
            InstrumentationRegistry.getArguments().getString("expectedCount")?.let{assertEquals(it.toInt(),capture.pulses.size)}
        } finally {link.close()}
    }
}
