package app.katmobile

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import io.kat.pocket.BleLink
import io.kat.pocket.RpcPipe
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class PreparedCompanion(
    val installed: CompanionStorage.State,
    val file: ByteArray,
    val manifest: CompanionManifest,
    val usb: UsbDevice?,
    val bluetooth: BluetoothDevice?
)

@SuppressLint("MissingPermission")
@Composable
internal fun CompanionCheck(usbFlipper: UsbDevice?, device: BluetoothDevice?, automatic: Boolean, close: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val manager = remember { context.getSystemService(UsbManager::class.java) }
    val scope = rememberCoroutineScope()
    var pending by remember { mutableStateOf<PreparedCompanion?>(null) }
    var show by remember { mutableStateOf(!automatic) }
    var done by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("Connect your Flipper to this phone with a USB OTG cable, then tap Try again.") }
    suspend fun <T> withDevice(usb: UsbDevice?, bluetooth: BluetoothDevice?, block: (RpcPipe) -> T): T =
        withContext(Dispatchers.IO) {
            if (usb != null) {
                CompanionUsbRpc(FlipperUsb(manager, usb)).use {
                    it.open()
                    block(it.rpc)
                }
            } else {
                val link = BleLink(context)
                try {
                    link.open(requireNotNull(bluetooth))
                    block(link.rpc)
                } finally { link.close() }
            }
        }

    fun check(usb: UsbDevice?, bluetooth: BluetoothDevice?) {
        if (usb != null && !manager.hasPermission(usb)) {
            val intent = Intent(context.packageName + ".COMPANION_USB_PERMISSION").setPackage(context.packageName)
            show = true
            manager.requestPermission(usb, PendingIntent.getBroadcast(context, 9, intent, PendingIntent.FLAG_IMMUTABLE))
            message = "Allow USB access on Android, then tap Try again."
            return
        }
        busy = true
        pending = null
        message = "Reading Flipper firmware and the installed FAP…"
        scope.launch {
            try {
                val installed = withDevice(usb, bluetooth, CompanionStorage::inspect)
                ReportSnapshot.lastRemote = installed.current?.versionLabel ?: "Not installed"
                message = "Downloading the official FAP and verifying SHA-256…"
                val (bytes, manifest) = CompanionPackage.fetch(UpdateFeed.fetch(), installed.firmware)
                val current = installed.current
                val label = current?.let { "Installed ${it.versionLabel}" } ?: "KAT Pocket Remote app not found"
                val version = "Official FAP ${manifest.versionLabel} · ${installed.firmware.directory}"
                message = when {
                    (installed.sdkApi != null && installed.sdkApi != manifest.api) ||
                        (current != null && current.api != manifest.api) -> "$label. $version. FAP API differs; installation unavailable."
                    current != null && Integer.compareUnsigned(current.version, manifest.version) >= 0 ->
                        run { done = true; "$label. $version. No update needed." }
                    else -> {
                        show = true
                        pending = PreparedCompanion(installed, bytes, manifest, usb, bluetooth)
                        if (current == null) "$label. Install KAT Pocket Remote ${manifest.versionLabel} on your Flipper?"
                        else "$label. Update to ${manifest.versionLabel} on your Flipper?"
                    }
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                message = (e.message ?: "Could not check Pocket Remote.") +
                    if (bluetooth != null) " If Bluetooth storage is unavailable, connect USB OTG and try again." else ""
            }
            finally { busy = false; if (!show) close() }
        }
    }

    LaunchedEffect(usbFlipper?.deviceName, device) {
        if (usbFlipper != null || device != null) check(usbFlipper, device)
    }
    if (!show) return
    AlertDialog(
        onDismissRequest = { if (!busy) close() },
        title = { Text("KAT Pocket Remote update") },
        text = {
            Column {
                Text(message)
                if (!busy && !done && pending == null) {
                    TextButton(onClick = {
                        if (device != null) check(null, device)
                        else {
                            val attached = SdrDevices.devices(manager).firstOrNull(SdrDevices::isFlipper)
                            if (attached != null) check(attached, null)
                            else message = "Flipper disconnected. Connect the USB OTG cable and try again."
                        }
                    }) { Text("Try again") }

                }
            }
        },
        confirmButton = {
            val update = pending
            if (update != null) {
                TextButton(enabled = !busy, onClick = {
                    busy = true
                    message = "Installing and verifying the FAP on the Flipper…"
                    scope.launch {
                        try {
                            withDevice(update.usb, update.bluetooth) {
                                CompanionStorage.install(it, update.installed, update.file, update.manifest)
                                check(CompanionStorage.inspect(it).current == update.manifest) { "Could not confirm installation. Check Flipper Status again." }
                            }
                            pending = null
                            ReportSnapshot.lastRemote = update.manifest.versionLabel
                            done = true
                            message = "Success! KAT Pocket Remote ${update.manifest.versionLabel} is installed. Open Apps → Sub-GHz → KAT Pocket Remote on your Flipper."
                        } catch (e: CancellationException) { throw e }
                        catch (e: Exception) {
                            pending = null
                            message = (e.message ?: "Installation interrupted.") +
                                if (update.bluetooth != null) " Close this dialog, select USB cable and try again over USB OTG." else " Reconnect the Flipper and check again."

                        } finally { busy = false }
                    }
                }) { Text(if (busy) "Installing…" else "Yes, install") }
            }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = close) { Text(if (pending != null) "No" else "Close") } }
    )
}
