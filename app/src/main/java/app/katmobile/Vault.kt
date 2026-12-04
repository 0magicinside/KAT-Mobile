package app.katmobile

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class Vault(private val context:Context) {
    private val file=AtomicFile(File(context.filesDir,"session.enc"))
    private companion object { val keyLock=Any() }
    private fun key():SecretKey = synchronized(keyLock){
        val store=KeyStore.getInstance("AndroidKeyStore").apply{load(null)}
        store.getKey("kat-mobile-session",null) as? SecretKey ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore").apply{
            init(KeyGenParameterSpec.Builder("kat-mobile-session",KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT).setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }
    private val encryptionKey by lazy { key() }
    fun seal(bytes:ByteArray):ByteArray {
        val cipher=Cipher.getInstance("AES/GCM/NoPadding").apply{init(Cipher.ENCRYPT_MODE,encryptionKey)}
        return cipher.iv+cipher.doFinal(bytes)
    }
    fun open(bytes:ByteArray):ByteArray {
        val cipher=Cipher.getInstance("AES/GCM/NoPadding").apply{init(Cipher.DECRYPT_MODE,encryptionKey,GCMParameterSpec(128,bytes.copyOfRange(0,12)))}
        return cipher.doFinal(bytes.copyOfRange(12,bytes.size))
    }
    @Synchronized fun save(state:Saved){
        val encrypted=seal(StateFormat.gson.toJson(state).toByteArray())
        val out=file.startWrite();try{out.write(encrypted);file.finishWrite(out)}catch(e:Exception){file.failWrite(out);throw e}
    }
    /** Move a session that cannot be read out of the way, kept beside it in the app's files, so new captures are saved again; its new name, or null. The file moved is the one [load] read: AtomicFile restores a leftover `.bak` over the base file. */
    @Synchronized fun keepAside():String? {
        val stamp=java.text.SimpleDateFormat("yyyyMMdd-HHmmss",java.util.Locale.US).format(java.util.Date())
        val name="session-unreadable-$stamp.enc"
        val backup=File(file.baseFile.path+".bak")
        val source=if(backup.exists())backup else file.baseFile
        if(!source.exists()||!source.renameTo(File(context.filesDir,name)))return null
        if(source==backup)file.baseFile.delete() else backup.delete()
        return name
    }
    @Synchronized fun load():Saved {
        if(!file.baseFile.exists()&&!File(file.baseFile.path+".bak").exists())return Saved()
        val bytes=file.openRead().use{it.readBytes()};require(bytes.size in 28..32*1024*1024)
        val cipher=Cipher.getInstance("AES/GCM/NoPadding").apply{init(Cipher.DECRYPT_MODE,key(),GCMParameterSpec(128,bytes.copyOfRange(0,12)))}
        return StateFormat.decode(String(cipher.doFinal(bytes.copyOfRange(12,bytes.size))))
    }
}
