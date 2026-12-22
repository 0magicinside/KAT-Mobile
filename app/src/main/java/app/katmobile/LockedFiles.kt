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

internal class VaultSpaceException : IOException("Not enough free space")
internal interface VaultStorage {
    fun available(dir: File): Long = dir.usableSpace
    fun writer(target: File, stream: OutputStream): OutputStream = stream
    fun committed(target: File) {}
    object Disk : VaultStorage
}

/** Only run with the library closed. Keep ciphertext until the entire restore succeeds. */
internal class LockedFiles(private val context: Context, private val key: ByteArray,
                           private val storage: VaultStorage = VaultStorage.Disk) {
    private val dir = context.noBackupFilesDir
    private val suffix = ".kat-vault-v1"
    private val prefsNames = listOf("command_names","settings_profiles_v1","remote-wifi-profiles","flipper_connections","iq-results","flipper_reports","rf_lab","fine_controls")
    private val pending = File(dir,"recordings-pending")
    private val rollback = mutableListOf<()->Unit>()
    private val retired = mutableListOf<File>()
    private val staged = mutableListOf<Pair<File, File>>()
    // A process can die after publishing an unlocked copy but before retiring its backup.
    // Delete only copies we created and only if BOTH sides still match the journal.
    private fun journal(id:String):File {
        val hash=MessageDigest.getInstance("SHA-256").digest(id.toByteArray())
        return File(dir,"restore-"+java.math.BigInteger(1,hash).toString(16))
    }
    private fun digest(file:File):ByteArray {
        val sum=MessageDigest.getInstance("SHA-256")
        file.inputStream().use { it.copyTo(matcher(sum)) }
        return sum.digest()
    }
    private fun mark(id:String, sealed:File, plain:ByteArray) {
        val record=journal(id)
        val fingerprint=digest(sealed)+plain
        reserve(record,64)
        check(record.createNewFile())
        FileOutputStream(record).use { it.write(fingerprint);it.fd.sync() }
    }
    private fun recover(id:String, sealed:File, current:()->ByteArray?, undo:()->Unit) {
        val record=journal(id)
        if(!record.isFile)return
        if(sealed.isFile) {
            val plain=current()
            if(plain!=null) {
                check(record.length()==64L && record.readBytes().contentEquals(digest(sealed)+plain))
                undo()
            }
        }
        remove(record)
    }
    private fun reserve(target: File, size: Long) {
        val parent = requireNotNull(target.parentFile)
        if (size < 0 || storage.available(parent) - 1024L*1024 < size) throw VaultSpaceException()
    }
    private fun sealedSize(n: Long) = n + 20 + 16 * maxOf(1L, (n + 262143) / 262144)
    private fun remove(file:File) { if(file.exists() && !file.delete()) throw IOException("Could not remove vault file") }
    private fun atomic(target: File, size:Long, write: (OutputStream) -> Unit) {
        reserve(target,size)
        val tmp = File(target.path + ".vault-part")
        check(!target.exists() && tmp.createNewFile())
        try {
            FileOutputStream(tmp).use { write(storage.writer(target,it)); it.fd.sync() }
            if (target.name.endsWith(suffix)) {
                Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
            } else {
                staged.add(tmp to target)
                rollback.add { remove(tmp) }
            }
        } catch (failure: Exception) {
            remove(tmp)
            throw failure
        }
    }
    private fun matcher(sum: MessageDigest) = object : OutputStream() {
        override fun write(b: Int) = sum.update(b.toByte())
        override fun write(b: ByteArray, off: Int, len: Int) = sum.update(b, off, len)
    }
    private fun protect(file: File, locking: Boolean, id: String) {
        val sealed = File(file.path + suffix)
        if (locking && file.isFile) {
            if (sealed.exists()) {
                verifyPair(file,sealed,id)
                remove(file)
                return
            }
            val sum = MessageDigest.getInstance("SHA-256")
            atomic(sealed,sealedSize(file.length())) { out ->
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
            storage.committed(sealed)
            remove(file)
        } else if (locking && sealed.isFile) {
            // A retry must authenticate already committed copies, too.
            sealed.inputStream().use { VaultStream.transform(it,matcher(MessageDigest.getInstance("SHA-256")),key,id) }
        } else if (!locking && sealed.isFile) {
            if (file.isFile) {
                verifyPair(file,sealed,id)
                rollback.add { remove(file) }
            } else {
                val sum=MessageDigest.getInstance("SHA-256")
                atomic(file,sealed.length()) { out ->
                    sealed.inputStream().use {
                        VaultStream.transform(it,java.security.DigestOutputStream(out,sum),key,id)
                    }
                }
                mark(id,sealed,sum.digest())
            }
            retired.add(sealed)
        }
    }
    private fun verifyPair(file: File, sealed: File, id: String) {
        val sum = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { it.copyTo(matcher(sum)) }
        val existing = sum.digest()
        sealed.inputStream().use { VaultStream.transform(it, matcher(sum), key, id) }
        check(existing.contentEquals(sum.digest()))
    }
    private fun serialize(data:Map<String,*>):ByteArray = ByteArrayOutputStream().also { out ->
                DataOutputStream(out).use { dst ->
                    dst.writeInt(data.size)
                    for ((k,v) in data.toSortedMap()) {
                        dst.writeUTF(k)
                        when (v) {
                            is String -> { dst.writeByte(1); val b=v.toByteArray(); dst.writeInt(b.size); dst.write(b) }
                            is Int -> { dst.writeByte(2); dst.writeInt(v) }
                            is Long -> { dst.writeByte(3); dst.writeLong(v) }
                            is Boolean -> { dst.writeByte(4); dst.writeBoolean(v) }
                            is Float -> { dst.writeByte(5); dst.writeFloat(v) }
                            is Set<*> -> { dst.writeByte(6); dst.writeInt(v.size); v.map { it as String }.sorted().forEach { dst.writeUTF(it) } }
                            else -> error("Unsupported setting")
                        }
                    }
                }
            }.toByteArray()
    private fun prefsDigest(data:Map<String,*>):ByteArray =
        MessageDigest.getInstance("SHA-256").digest(serialize(data))
    private fun preferences(name: String, locking: Boolean) {
        val prefs = context.getSharedPreferences(name, 0)
        val encrypted = File(dir, "prefs-$name$suffix")
        if (locking) {
            val data = prefs.all
            if (data.isEmpty()) {
                if(encrypted.exists()) encrypted.inputStream().use {
                    VaultStream.transform(it,matcher(MessageDigest.getInstance("SHA-256")),key,name)
                }
                return
            }
            if (encrypted.exists()) {
                val sealed = ByteArrayOutputStream()
                encrypted.inputStream().use { VaultStream.transform(it, sealed, key, name) }
                // Written after a first try at locking had sealed them (see below).
                if (readPrefs(sealed.toByteArray()) != data) { check(prefs.edit().clear().commit()); return }
            }
            val bytes=serialize(data)
            if (!encrypted.exists()) atomic(encrypted,sealedSize(bytes.size.toLong())) { VaultStream.transform(bytes.inputStream(), it, key, name, bytes.size.toLong()) }
            val verified = ByteArrayOutputStream()
            encrypted.inputStream().use { VaultStream.transform(it, verified, key, name) }
            check(readPrefs(verified.toByteArray()) == data)
            reserve(encrypted,0)
            check(prefs.edit().clear().commit())
        } else if (encrypted.exists()) {
            val bytes = ByteArrayOutputStream()
            encrypted.inputStream().use { VaultStream.transform(it, bytes, key, name) }
            val values=readPrefs(bytes.toByteArray())
            // Other values beside the sealed ones were written after the vault closed (an export that ended
            // late, a Flipper connected while locking): the sealed copy is the user's. This was an error,
            // and with it no PIN opened the vault again.
            if(prefs.all.isNotEmpty() && prefs.all != values) check(prefs.edit().clear().commit())
            reserve(encrypted,bytes.size().toLong()*6)
            if(prefs.all.isEmpty()) mark(name,encrypted,prefsDigest(values))
            rollback.add { check(prefs.edit().clear().commit()) }
            val editor=prefs.edit()
            for ((k,v) in values) when(v) {
                is String -> editor.putString(k,v)
                is Int -> editor.putInt(k,v)
                is Long -> editor.putLong(k,v)
                is Boolean -> editor.putBoolean(k,v)
                is Float -> editor.putFloat(k,v)
                is Set<*> -> editor.putStringSet(k,v.filterIsInstance<String>().toSet())
            }
            check(editor.commit())
            retired.add(encrypted)
        }
    }
    private fun readPrefs(bytes:ByteArray):Map<String,Any> = buildMap {
        DataInputStream(bytes.inputStream()).use { src ->
            repeat(src.readInt()) {
                val k=src.readUTF()
                put(k,when (src.readByte().toInt()) {
                    1 -> String(ByteArray(src.readInt()).also { src.readFully(it) }, Charsets.UTF_8)
                    2 -> src.readInt()
                    3 -> src.readLong()
                    4 -> src.readBoolean()
                    5 -> src.readFloat()
                    6 -> List(src.readInt()) { src.readUTF() }.toSet()
                    else -> error("Invalid setting")
                })
            }
            check(src.read()==-1)
        }
    }
    private fun entries(): List<Pair<File,String>> = buildList {
        for (name in listOf("signals.db","signals.db-wal","signals.db-shm","signals.db-journal"))
            add(context.getDatabasePath(name) to name)
        for (name in listOf("session.enc","session.enc.bak")) add(File(context.filesDir,name) to name)
        val root=context.getExternalFilesDir(null) ?: error("Storage unavailable")
        val folder=File(root,"recordings")
        check(!pending.exists() || folder.isDirectory)
        if(folder.isDirectory) {
            val files=requireNotNull(folder.listFiles()).filter { it.isFile }
            for (name in files.map { it.name.removeSuffix(".vault-part").removeSuffix(suffix) }.distinct()) {
                check(name.isNotEmpty() && name!="." && name!="..")
                add(File(folder,name) to "recordings/$name")
            }
        }
    }
    fun cleanup() {
        for(name in prefsNames) {
            remove(File(dir,"prefs-$name$suffix.vault-part"))
            val prefs=context.getSharedPreferences(name,0)
            recover(name,File(dir,"prefs-$name$suffix"),
                { prefs.all.takeIf { it.isNotEmpty() }?.let(::prefsDigest) },
                { check(prefs.edit().clear().commit()) })
        }
        for((file,id) in entries()) {
            recover(id,File(file.path+suffix),{ if(file.isFile) digest(file) else null },{ remove(file) })
            val sealed=File(file.path+suffix)
            // Only remove staging files with their corresponding source still present.
            if(sealed.isFile) remove(File(file.path+".vault-part"))
            if(file.isFile) remove(File(sealed.path+".vault-part"))
        }
    }
    fun run(locking: Boolean) {
        retired.clear()
        cleanup()
        val items=entries()
        for((file,_) in items) {
            val sealed=File(file.path+suffix)
            if(locking && file.isFile && !sealed.exists()) reserve(sealed,sealedSize(file.length()))
            if(!locking && sealed.isFile && !file.exists()) reserve(file,sealed.length())
        }
        if(locking && items.any { it.second.startsWith("recordings/") } && !pending.exists()) {
            reserve(pending,1)
            check(pending.createNewFile())
        }
        try {
            for((file,id) in items) protect(file,locking,id)
            for(name in prefsNames) preferences(name,locking)
            for((tmp,target) in staged) {
                check(!target.exists())
                Files.move(tmp.toPath(),target.toPath(),StandardCopyOption.ATOMIC_MOVE)
                rollback.add { remove(target) }
                storage.committed(target)
            }
        } catch(e:Exception) {
            for(undo in rollback.asReversed()) try { undo() } catch(failure:Exception) { e.addSuppressed(failure) }
            throw e
        } finally { rollback.clear(); staged.clear() }
        // Once any backup is removed the corresponding restored file is the only copy.
        if(!locking) {
            retired.forEach(::remove)
            retired.clear()
            for((_,id) in items) remove(journal(id))
            for(name in prefsNames) remove(journal(name))
            remove(pending)
        }
    }
}
