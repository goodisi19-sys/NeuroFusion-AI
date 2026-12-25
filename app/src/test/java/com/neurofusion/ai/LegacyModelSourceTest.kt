package com.neurofusion.ai

import org.junit.Test
import org.junit.Assert.*
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class LegacyModelSourceTest {
    private val bytes=byteArrayOf(71,71,85,70)+ByteArray(128){it.toByte()}
    private val spec=BundledModel("fixture",ModelRole.MAIN,"models/fixture.gguf",bytes.size.toLong(),
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it.toInt() and 255)})
    private val target="assets/"+spec.asset
    private fun archive(vararg entries: Pair<String,ByteArray>, stored:Boolean=true):ByteArray {
        val out=ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            entries.forEach { (name,data) ->
                val entry=ZipEntry(name)
                if(stored) {
                    entry.method=ZipEntry.STORED;entry.size=data.size.toLong();entry.compressedSize=entry.size
                    entry.crc=CRC32().apply{update(data)}.value
                }
                zip.putNextEntry(entry);zip.write(data);zip.closeEntry()
            }
        }
        return out.toByteArray()
    }
    private fun withDir(run:(File)->Unit){val d=Files.createTempDirectory("migration").toFile();try{run(d)}finally{d.deleteRecursively()}}
    @Test fun exactPublicCertificateOnly(){
        val pin=LegacyModelSource.OLD_CERT_SHA256
        assertTrue(LegacyModelSource.trustedCertificate(listOf(pin)))
        assertFalse(LegacyModelSource.trustedCertificate(emptyList()))
        assertFalse(LegacyModelSource.trustedCertificate(listOf("00".repeat(32))))
        assertFalse(LegacyModelSource.trustedCertificate(listOf(pin,pin)))
        assertFalse(LegacyModelSource.trustedCertificate(listOf(pin.uppercase())))
    }
    @Test fun streamingExactAssetThenCacheWithoutReopen(){withDir{dir ->
        val apk=archive("AndroidManifest.xml" to byteArrayOf(1,2),target to bytes,"unrelated" to byteArrayOf(3))
        val dest=File(dir,spec.fileName)
        var opens=0
        repeat(2){BundledModels.install(spec,dest,{opens++;LegacyModelSource.openApkAsset(apk.inputStream(),spec)},{Long.MAX_VALUE})}
        assertArrayEquals(bytes,dest.readBytes());assertEquals(1,opens)
        assertFalse(File(dir,"AndroidManifest.xml").exists());assertFalse(File(dir,"unrelated").exists())
    }}
    @Test fun rejectWrongPathWrongSizeAndCompressedAsset(){
        val examples=listOf(archive("assets/other.gguf" to bytes),archive(target to bytes.copyOf(100)),archive(target to bytes,stored=false))
        for(apk in examples){
            try{LegacyModelSource.openApkAsset(apk.inputStream(),spec).use{it.readBytes()};fail("Accepted wrong source")}
            catch(e:Exception){assertTrue(e is IllegalArgumentException || e is IllegalStateException)}
        }
    }
    @Test fun scanLimitsAndCancellation(){
        val apk=archive("large" to ByteArray(1024),target to bytes)
        try { LegacyModelSource.openApkAsset(apk.inputStream(),spec,scanLimit=64).close();fail("unbounded raw scan") } catch(_:IllegalArgumentException){}
        val compressed=archive("large" to ByteArray(4096),target to bytes,stored=false)
        try { LegacyModelSource.openApkAsset(compressed.inputStream(),spec,scanLimit=512).close();fail("unbounded inflated scan") } catch(_:IllegalArgumentException){}
        try { LegacyModelSource.openApkAsset(apk.inputStream(),spec,entryLimit=1).close();fail("unbounded entries") } catch(_:IllegalStateException){}
        try { LegacyModelSource.openApkAsset(apk.inputStream(),spec,{throw CancellationException()}).close();fail("cancel ignored") } catch(_:CancellationException){}
    }
    @Test fun alteredAndCancelledModelNeverPublished(){withDir{dir ->
        val wrong=bytes.copyOf().also{it[10]=0};val imported=File(dir,"local-model.gguf").apply{writeText("user")}
        val dest=File(dir,spec.fileName)
        try { BundledModels.install(spec,dest,{LegacyModelSource.openApkAsset(archive(target to wrong).inputStream(),spec)},{Long.MAX_VALUE});fail("accepted wrong digest") }
        catch(_:IllegalArgumentException){}
        assertFalse(dest.exists())
        var tick=0
        try { BundledModels.install(spec,dest,{LegacyModelSource.openApkAsset(archive(target to bytes).inputStream(),spec)},{Long.MAX_VALUE},{if(++tick>=3)throw CancellationException()});fail("cancel ignored")}
        catch(_:CancellationException){}
        assertFalse(dest.exists());assertEquals("user",imported.readText());assertEquals(1,dir.listFiles()!!.size)
    }}
}
