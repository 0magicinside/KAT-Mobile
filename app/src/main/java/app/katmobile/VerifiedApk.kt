package app.katmobile

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.content.FileProvider
import kotlinx.coroutines.*
import java.io.File
import java.net.URL
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection

internal object VerifiedApk {
    private const val appId="io.karazajac.katmobile"
    private const val signer="4c2bd5530ca2a00c3039769fd19992c5344f95861c7321494deea89d824d6e00"
    private const val maxBytes=128L*1024*1024
    private fun hex(bytes:ByteArray)=bytes.joinToString(""){"%02x".format(it)}
    private fun directory(c:Context)=File(c.cacheDir,"kat-updates").apply{mkdirs()}
    private fun archive(c:Context,v:String):File {
        require(Regex("""[0-9]{1,5}\.[0-9]{1,5}\.[0-9]{1,5}""").matches(v))
        return File(directory(c),"KAT-Mobile-$v.apk")
    }
    @Suppress("DEPRECATION")
    private fun verify(c:Context,file:File,v:String) {
        val info=c.packageManager.getPackageArchiveInfo(file.path,PackageManager.GET_SIGNATURES)
        require(info?.packageName==appId && info.versionName==v){"Unexpected APK package or version"}
        val signature=info?.signatures?.singleOrNull() ?: error("APK signing certificate missing")
        check(hex(MessageDigest.getInstance("SHA-256").digest(signature.toByteArray()))==signer){"APK signing certificate mismatch"}
    }
    suspend fun download(c:Context,release:OfficialRelease,progress:(Int)->Unit)=withContext(Dispatchers.IO){
        val expected=release.digest?.removePrefix("sha256:").orEmpty()
        require(Regex("[0-9a-f]{64}").matches(expected)){"GitHub did not provide a SHA-256 digest"}
        val target=archive(c,release.version)
        val temp=File.createTempFile("download-",".part",directory(c))
        var url=URL(requireNotNull(release.apk))
        try {
            for(hop in 0..5){
                require(url.protocol=="https" && (url.host=="github.com" || url.host=="release-assets.githubusercontent.com" || url.host=="objects.githubusercontent.com")){"Unexpected download host"}
                val connection=url.openConnection() as HttpsURLConnection
                try {
                    connection.instanceFollowRedirects=false
                    connection.connectTimeout=10000
                    connection.readTimeout=20000
                    val code=connection.responseCode
                    if(code in setOf(301,302,303,307,308)){
                        url=URL(url,connection.getHeaderField("Location") ?: error("Missing download redirect"))
                        continue
                    }
                    check(code==200){"GitHub returned HTTP $code"}
                    val size=connection.contentLengthLong
                    require(size<=maxBytes){"Download too large"}
                    val hash=MessageDigest.getInstance("SHA-256")
                    var total=0L
                    var previous=-1
                    connection.inputStream.use{input->temp.outputStream().buffered().use{output->
                        val buffer=ByteArray(32768)
                        while(true){
                            ensureActive()
                            val n=input.read(buffer)
                            if(n<0)break
                            total+=n
                            check(total<=maxBytes){"Download too large"}
                            hash.update(buffer,0,n)
                            output.write(buffer,0,n)
                            val pct=if(size>0)(total*100/size).toInt().coerceAtMost(100) else 0
                            if(pct!=previous){previous=pct;withContext(Dispatchers.Main){progress(pct)}}
                        }
                    }}
                    check(hex(hash.digest())==expected){"Downloaded file failed SHA-256 verification"}
                    verify(c,temp,release.version)
                    android.system.Os.rename(temp.path,target.path)
                    directory(c).listFiles()?.filter{it!=target && it.extension=="apk"}?.forEach{it.delete()}
                    return@withContext
                }finally{connection.disconnect()}
            }
            error("Too many download redirects")
        }finally{temp.delete()}
    }
    fun install(c:Context,version:String){
        val file=archive(c,version)
        check(file.isFile){"Downloaded file is missing; check for updates again"}
        val uri=FileProvider.getUriForFile(c,c.packageName+".iqfiles",file)
        c.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri,"application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
    }
}
