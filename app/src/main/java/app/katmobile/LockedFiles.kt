package app.katmobile

import android.content.Context
import java.io.*
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Each record authenticates its file, position and total length, including the empty file. */
internal object VaultStream {
    private const val CHUNK = 256 * 1024
    fun transform(input: InputStream, output: OutputStream, key: ByteArray, name: String, length: Long? = null) {
        val src = DataInputStream(input)
        val dst = DataOutputStream(output)
        val encrypt = length != null
        val nonce = if (encrypt) PinEnvelope.random(12) else ByteArray(12).also { src.readFully(it) }
        val size = length ?: src.readLong()
        require(size >= 0)
        if (encrypt) { dst.write(nonce); dst.writeLong(size) }
        val secret = SecretKeySpec(key, "AES")
        var offset = 0L
        val buffer = ByteArray(CHUNK + 16)
        do {
            val count = minOf(size - offset, CHUNK.toLong()).toInt()
            val iv = ByteBuffer.wrap(nonce.clone()).apply { putLong(4, getLong(4) xor (offset / CHUNK)) }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(if (encrypt) Cipher.ENCRYPT_MODE else Cipher.DECRYPT_MODE, secret, GCMParameterSpec(128, iv.array()))
            cipher.updateAAD(ByteBuffer.allocate(16).putLong(size).putLong(offset).array())
            cipher.updateAAD(name.toByteArray())
            val n = if (encrypt) count else count + 16
            src.readFully(buffer, 0, n)
            dst.write(cipher.doFinal(buffer, 0, n))
            offset += count
        } while (offset < size)
        check(src.read() == -1)
        dst.flush()
    }
}

/** Only run with the library closed. Never replace the source before checking the new copy. */
internal class LockedFiles(private val context: Context, private val key: ByteArray) {
    private val dir = context.noBackupFilesDir
    private val suffix = ".kat-vault-v1"
    private fun atomic(target: File, write: (OutputStream) -> Unit) {
        val tmp = File(target.path + ".vault-part")
        try {
            FileOutputStream(tmp).use { write(it); it.fd.sync() }
            Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally { tmp.delete() }
    }
    private fun matcher(sum: MessageDigest) = object : OutputStream() {
        override fun write(b: Int) = sum.update(b.toByte())
        override fun write(b: ByteArray, off: Int, len: Int) = sum.update(b, off, len)
    }
    private fun protect(file: File, locking: Boolean, id: String) {
        val sealed = File(file.path + suffix)
        if (locking && file.isFile) {
            check(!sealed.exists())
            val sum = MessageDigest.getInstance("SHA-256")
            atomic(sealed) { out ->
                java.security.DigestInputStream(file.inputStream(), sum).use {
                    VaultStream.transform(it, out, key, id, file.length())
                }
            }
            val digest = sum.digest()
            try {
                sealed.inputStream().use {
                    VaultStream.transform(it, matcher(sum), key, id)
                }
                check(digest.contentEquals(sum.digest()))
            } catch (e: Exception) { sealed.delete(); throw e }
            check(file.delete())
        } else if (!locking && sealed.isFile) {
            if (file.isFile) {
                // Interrupted between commit and removal. Never overwrite a different source.
                val sum = MessageDigest.getInstance("SHA-256")
                file.inputStream().use { it.copyTo(matcher(sum)) }
                val existing = sum.digest()
                sealed.inputStream().use { VaultStream.transform(it, matcher(sum), key, id) }
                check(existing.contentEquals(sum.digest()))
            } else atomic(file) { out -> sealed.inputStream().use { VaultStream.transform(it, out, key, id) } }
            check(sealed.delete())
        }
    }
    private fun preferences(name: String, locking: Boolean) {
        val prefs = context.getSharedPreferences(name, 0)
        val encrypted = File(dir, "prefs-$name$suffix")
        if (locking) {
            val data = prefs.all
            if (data.isEmpty()) return
            val bytes = ByteArrayOutputStream().also { out ->
                DataOutputStream(out).use { dst ->
                    dst.writeInt(data.size)
                    for ((k,v) in data) {
                        dst.writeUTF(k)
                        when (v) {
                            is String -> { dst.writeByte(1); val b=v.toByteArray(); dst.writeInt(b.size); dst.write(b) }
                            is Int -> { dst.writeByte(2); dst.writeInt(v) }
                            is Long -> { dst.writeByte(3); dst.writeLong(v) }
                            is Boolean -> { dst.writeByte(4); dst.writeBoolean(v) }
                            is Float -> { dst.writeByte(5); dst.writeFloat(v) }
                            is Set<*> -> { dst.writeByte(6); dst.writeInt(v.size); v.forEach { dst.writeUTF(it as String) } }
                            else -> error("Unsupported setting")
                        }
                    }
                }
            }.toByteArray()
            check(!encrypted.exists())
            atomic(encrypted) { VaultStream.transform(bytes.inputStream(), it, key, name, bytes.size.toLong()) }
            val verified = ByteArrayOutputStream()
            encrypted.inputStream().use { VaultStream.transform(it, verified, key, name) }
            check(verified.toByteArray().contentEquals(bytes))
            check(prefs.edit().clear().commit())
        } else if (encrypted.exists()) {
            val bytes = ByteArrayOutputStream()
            encrypted.inputStream().use { VaultStream.transform(it, bytes, key, name) }
            val editor = prefs.edit()
            DataInputStream(bytes.toByteArray().inputStream()).use { src ->
                repeat(src.readInt()) {
                    val k = src.readUTF()
                    when (src.readByte().toInt()) {
                        1 -> editor.putString(k, String(ByteArray(src.readInt()).also { src.readFully(it) }, Charsets.UTF_8))
                        2 -> editor.putInt(k, src.readInt())
                        3 -> editor.putLong(k, src.readLong())
                        4 -> editor.putBoolean(k, src.readBoolean())
                        5 -> editor.putFloat(k, src.readFloat())
                        6 -> editor.putStringSet(k, List(src.readInt()) { src.readUTF() }.toSet())
                        else -> error("Invalid setting")
                    }
                }
            }
            check(editor.commit())
            check(encrypted.delete())
        }
    }
    fun run(locking: Boolean) {
        for (name in listOf("signals.db", "signals.db-wal", "signals.db-shm", "signals.db-journal"))
            protect(context.getDatabasePath(name), locking, name)
        for (name in listOf("session.enc", "session.enc.bak"))
            protect(File(context.filesDir, name), locking, name)
        for (name in listOf("command_names","settings_profiles_v1","remote-wifi-profiles","flipper_connections","iq-results","flipper_reports"))
            preferences(name, locking)
        val root = context.getExternalFilesDir(null)
        val pending = File(dir,"recordings-pending")
        if (root == null) { check(!pending.exists() && !locking); return }
        val folder = File(root, "recordings")
        val files = if (folder.exists()) requireNotNull(folder.listFiles()).toList() else emptyList()
        if (locking && files.isNotEmpty()) pending.writeText("1")
        for (item in files.filter { it.isFile && it.name.endsWith(suffix) != locking && !it.name.endsWith(".vault-part") }) {
            val name = item.name.removeSuffix(suffix)
            protect(File(folder,name), locking, "recordings/$name")
        }
        if (!locking) {
            check(!pending.exists() || folder.isDirectory)
            pending.delete()
        }
    }
}
