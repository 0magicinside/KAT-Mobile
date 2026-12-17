package app.katmobile

import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class IqShareProvider : FileProvider()

internal suspend fun shareIq(context: Context, file: File, zip: Boolean, includeNotes: Boolean = false) {
    val attachment = withContext(Dispatchers.IO) {
        check(file.isFile) { "Recording is unavailable" }
        if (!zip) return@withContext file
        val root = File(context.cacheDir, "iq-share").apply { mkdirs() }
        val expires = System.currentTimeMillis() - 24L * 60 * 60 * 1000
        root.listFiles()?.filter { it.lastModified() < expires }?.forEach { it.delete() }
        val result = File(root, file.name + (if (includeNotes) "-annotated" else "") + "-sigmf.zip")
        val temp = File.createTempFile("iq-", ".tmp", root)
        try {
            check(root.usableSpace > file.length() + 4L * 1024 * 1024) { "Not enough space to prepare the ZIP" }
            temp.outputStream().use { exportSigmf(file, it, Hub.settings.value, includeNotes) }
            check(temp.renameTo(result)) { "Could not prepare the ZIP" }
            result
        } finally {
            temp.delete()
        }
    }
    val uri = FileProvider.getUriForFile(context, context.packageName + ".iqfiles", attachment)
    val send = Intent(Intent.ACTION_SEND).apply {
        type = if (zip) "application/zip" else "application/octet-stream"
        putExtra(Intent.EXTRA_STREAM, uri)
        clipData = ClipData.newRawUri(attachment.name, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(send, "Share IQ recording"))
}
