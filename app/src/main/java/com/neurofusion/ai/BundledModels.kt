package com.neurofusion.ai

import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

enum class ModelRole { MAIN, DRAFT, EMBEDDING }
data class BundledModel(val id:String,val role:ModelRole,val asset:String,val bytes:Long,val sha256:String,val context:Int=LocalPolicy.CONTEXT) {
    val fileName get() = "bundled-$id-${sha256.take(16)}.gguf"
}
object BundledModels {
    // Additional roles remain absent until separately evaluated and shipped.
    val registry = listOf(BundledModel("qwen3-4b-instruct-2507-q3_k_s", ModelRole.MAIN,
        "models/Qwen3-4B-Instruct-2507-Q3_K_S.gguf",1886997600L,
        "0ce20058cc0ed6b6c9213bb383589327e458c12ffce0842fc96867042d669c75",context=1024))
    private const val RESERVE = 512L*1024*1024
    private fun hex(bytes:ByteArray) = bytes.joinToString("") { "%02x".format(it.toInt() and 255) }
    private fun marker(file:File)=File(file.parentFile,file.name+".verified")
    private fun markerValue(file:File,spec:BundledModel)="${spec.sha256}:${file.length()}:${file.lastModified()}"
    private fun trustedMarker(file:File,spec:BundledModel)=file.isFile && file.length()==spec.bytes &&
        runCatching { marker(file).readText()==markerValue(file,spec) }.getOrDefault(false)
    private fun recordVerified(file:File,spec:BundledModel){
        // App-private metadata only; missing or changed marker triggers a full digest.
        val temp=File.createTempFile("verified-${spec.id}-",".partial",file.parentFile)
        try{
            temp.writeText(markerValue(file,spec))
            Files.move(temp.toPath(),marker(file).toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
        }finally{temp.delete()}
    }
    private fun verified(file:File, spec:BundledModel, checkpoint:()->Unit):Boolean {
        if (!file.isFile || file.length()!=spec.bytes) return false
        val md=MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf=ByteArray(1024*1024)
            while(true){ checkpoint(); val n=input.read(buf); if(n<0)break;if(n>0)md.update(buf,0,n) }
        }
        return hex(md.digest())==spec.sha256
    }
    // Caller must supply the app-private, descriptor-specific destination, not imported GGUF.
    // Atomic move only; never expose a partial model. Cancellation leaves previous model alone.
    @Synchronized fun install(spec:BundledModel, dest:File, open:()->InputStream,
        usable:()->Long, checkpoint:()->Unit={}, progress:(Long)->Unit={}) : File {
        require(dest.name==spec.fileName && spec.bytes>24 && spec.sha256.matches(Regex("[a-f0-9]{64}")))
        checkpoint()
        val parent=checkNotNull(dest.parentFile)
        parent.listFiles()?.filter { (it.name.startsWith("bundle-${spec.id}-") || it.name.startsWith("verified-${spec.id}-")) && it.name.endsWith(".partial") }?.forEach { it.delete() }
        if(trustedMarker(dest,spec)) return dest
        if(verified(dest,spec,checkpoint)){recordVerified(dest,spec);return dest}
        marker(dest).delete()
        require(usable() >= spec.bytes+RESERVE){"Недостаточно места для встроенной модели (нужно еще около ${(spec.bytes+RESERVE)/1048576} МБ)."}
        val temp=File.createTempFile("bundle-${spec.id}-", ".partial",parent)
        try {
            val md=MessageDigest.getInstance("SHA-256")
            var count=0L
            open().use { input ->
                FileOutputStream(temp).use { output ->
                    val buffer=ByteArray(1024*1024)
                    while(true){
                        checkpoint()
                        val n=input.read(buffer); if(n<0)break;if(n==0)continue
                        require(count+n<=spec.bytes){"Размер встроенной модели не совпадает"}
                        require(usable()>=RESERVE+n){"Недостаточно места"}
                        output.write(buffer,0,n);md.update(buffer,0,n);count+=n;progress(count)
                    }
                    output.fd.sync()
                }
            }
            require(count==spec.bytes && hex(md.digest())==spec.sha256){"Контрольная сумма встроенной модели не совпадает"}
            val magic=ByteArray(4); java.io.DataInputStream(temp.inputStream()).use{it.readFully(magic)}
            require(magic.contentEquals(byteArrayOf(71,71,85,70))){"Встроенная модель не GGUF"}
            checkpoint()
            Files.move(temp.toPath(),dest.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
            recordVerified(dest,spec)
            return dest
        } finally { temp.delete() }
    }
}
