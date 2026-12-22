package app.katmobile

import android.content.Context
import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.*
import org.junit.Assert.*
import java.io.*

class VaultStorageTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext
    private val key = PinEnvelope.random(32)
    private val bytes = PinEnvelope.random(650123)
    private lateinit var root: File
    private lateinit var context: Context
    private val suffix = ".kat-vault-v1"
    private val names = listOf("signals.db","session.enc","recordings/example.bin")
    private val prefNames = mutableSetOf<String>()
    private class Interrupted : Error()

    @Before fun start() {
        Assume.assumeTrue(app.packageName.endsWith(".cookie.qa"))
        root = java.nio.file.Files.createTempDirectory(app.cacheDir.toPath(),"vault-test").toFile()
        context = object: ContextWrapper(app) {
            override fun getNoBackupFilesDir() = root
            override fun getFilesDir() = root
            override fun getExternalFilesDir(type:String?) = root
            override fun getDatabasePath(name:String) = File(root,name)
            override fun getSharedPreferences(name:String,mode:Int):android.content.SharedPreferences {
                val id=root.name+"-"+name
                prefNames.add(id)
                return app.getSharedPreferences(id,0)
            }
        }
        names.forEach { File(root,it).apply { parentFile!!.mkdirs(); writeBytes(bytes) } }
        check(context.getSharedPreferences("command_names",0).edit().putString("fixture","text").commit())
    }

    @After fun finish() {
        if(::root.isInitialized) root.deleteRecursively()
        prefNames.forEach { app.deleteSharedPreferences(it) }
    }

    private fun clean() = assertFalse(root.walk().any { it.name.endsWith(".vault-part") })
    private fun checkData() {
        names.forEach { assertArrayEquals(bytes,File(root,it).readBytes()) }
        assertEquals("text",context.getSharedPreferences("command_names",0).getString("fixture",null))
        clean()
    }
    private fun retry() {
        LockedFiles(context,key).run(true)
        clean()
        names.forEach { assertFalse(File(root,it).exists()); assertTrue(File(root,it+suffix).exists()) }
        assertTrue(context.getSharedPreferences("command_names",0).all.isEmpty())
        LockedFiles(context,key).run(false)
        checkData()
    }

    private fun exercise(index:Int, locking:Boolean, fault:String) {
        if(!locking) LockedFiles(context,key).run(true)
        val targetFile=File(root,names[index]+if(locking)suffix else "")
        val storage=object:VaultStorage {
            override fun writer(target:File,stream:OutputStream):OutputStream {
                if(target!=targetFile || fault=="commit")return stream
                return object:FilterOutputStream(stream) {
                    var remaining=300000
                    override fun write(b:ByteArray,off:Int,len:Int) {
                        val count=minOf(len,remaining)
                        out.write(b,off,count)
                        remaining-=count
                        if(count<len) {
                            if(fault=="crash")throw Interrupted()
                            throw IOException("ENOSPC")
                        }
                    }
                }
            }
            override fun committed(target:File) {
                if(target==targetFile && fault=="commit")throw Interrupted()
            }
        }
        val failure=runCatching { LockedFiles(context,key,storage).run(locking) }.exceptionOrNull()
        if(fault=="full") {
            assertEquals("ENOSPC",failure?.message)
            clean()
            if(!locking) names.forEach { assertFalse(File(root,it).exists()) }
        } else assertTrue(failure.toString(),failure is Interrupted)
        if(locking) assertArrayEquals(bytes,File(root,names[index]).readBytes())
        else assertTrue(File(root,names[index]+suffix).isFile)
        LockedFiles(context,key).cleanup()
        clean()
        if(!locking) {
            names.forEach { assertFalse(File(root,it).exists()) }
            assertTrue(context.getSharedPreferences("command_names",0).all.isEmpty())
        }
        retry()
    }
    @Test fun sessionLockFull() = exercise(1,true,"full")
    @Test fun sessionLockCrash() = exercise(1,true,"crash")
    @Test fun sessionLockCommit() = exercise(1,true,"commit")
    @Test fun sessionUnlockFull() = exercise(1,false,"full")
    @Test fun sessionUnlockCrash() = exercise(1,false,"crash")
    @Test fun sessionUnlockCommit() = exercise(1,false,"commit")
    @Test fun recordingLockFull() = exercise(2,true,"full")
    @Test fun recordingLockCrash() = exercise(2,true,"crash")
    @Test fun recordingLockCommit() = exercise(2,true,"commit")
    @Test fun recordingUnlockFull() = exercise(2,false,"full")
    @Test fun recordingUnlockCrash() = exercise(2,false,"crash")
    @Test fun recordingUnlockCommit() = exercise(2,false,"commit")

    @Test fun lowSpaceBeforeWrite() {
        val low=object:VaultStorage { override fun available(dir:File)=0L }
        assertThrows(VaultSpaceException::class.java){ LockedFiles(context,key,low).run(true) }
        checkData()
        LockedFiles(context,key).run(true)
        assertThrows(VaultSpaceException::class.java){ LockedFiles(context,key,low).run(false) }
        names.forEach { assertFalse(File(root,it).exists()) }
        retry()
    }
    /** A setting written after the vault sealed them (an export that ended late, a Flipper connected while
     * locking) does not keep it shut: no unlock succeeded any more. The sealed settings are the user's. */
    @Test fun aSettingWrittenBehindTheVaultDoesNotLockItForGood() {
        for(retrySealing in listOf(false,true)) {
            LockedFiles(context,key).run(true)
            for(name in listOf("command_names","flipper_reports"))
                assertTrue(context.getSharedPreferences(name,0).edit().putString("late","write").commit())
            // The lock tried again (it had been interrupted), or the next unlock.
            if(retrySealing) LockedFiles(context,key).run(true)
            LockedFiles(context,key).run(false)
            checkData()
            assertNull(context.getSharedPreferences("command_names",0).getString("late",null))
            context.getSharedPreferences("flipper_reports",0).edit().clear().commit()
        }
    }
    @Test fun conflictingCopiesAreNeverOverwritten() {
        LockedFiles(context,key).run(true)
        val original=File(root,names[0])
        original.writeText("different")
        for(lock in listOf(false,true)) {
            assertTrue(runCatching { LockedFiles(context,key).run(lock) }.isFailure)
            assertEquals("different",original.readText())
            assertTrue(File(original.path+suffix).exists())
        }
    }
}
