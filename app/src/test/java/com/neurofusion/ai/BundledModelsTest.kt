package com.neurofusion.ai
import org.junit.Test
import org.junit.Assert.*
import java.io.File
import java.security.MessageDigest
import java.nio.file.Files
class BundledModelsTest {
    private val bytes=byteArrayOf(71,71,85,70)+ByteArray(128){it.toByte()}
    private val spec=BundledModel("fixture",ModelRole.MAIN,"fixture.gguf",bytes.size.toLong(),
       MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it.toInt() and 255)})
    private fun withDir(run:(File)->Unit){val d=Files.createTempDirectory("models").toFile();try{run(d)}finally{d.deleteRecursively()}}
    @Test fun pinnedPrimaryAndMemory(){
        val m=BundledModels.registry.single()
        assertEquals(ModelRole.MAIN,m.role)
        assertEquals("qwen3-4b-instruct-2507-q3_k_s",m.id)
        assertEquals("models/Qwen3-4B-Instruct-2507-Q3_K_S.gguf",m.asset)
        assertEquals(1886997600L,m.bytes)
        assertEquals("0ce20058cc0ed6b6c9213bb383589327e458c12ffce0842fc96867042d669c75",m.sha256)
        assertEquals(1024,m.context)
        assertEquals(2048,spec.context)
        assertTrue(LocalPolicy.canLoad(m.bytes,3276910592L))
        assertTrue(LocalPolicy.canLoad(m.bytes,m.bytes+LocalPolicy.RAM_HEADROOM))
        assertFalse(LocalPolicy.canLoad(m.bytes,m.bytes+LocalPolicy.RAM_HEADROOM-1))
        assertFalse(LocalPolicy.canLoad(m.bytes,3200000000L))
    }
    @Test fun validInstallAndReuse(){withDir{ d ->
        val f=File(d,spec.fileName);var opens=0
        repeat(2){BundledModels.install(spec,f,{opens++;bytes.inputStream()},{Long.MAX_VALUE})}
        assertArrayEquals(bytes,f.readBytes());assertEquals(1,opens)
    }}
    @Test fun incrementalUpdateReusesExactVerifiedCache(){withDir{d ->
        val f=File(d,spec.fileName)
        BundledModels.install(spec,f,{bytes.inputStream()},{Long.MAX_VALUE})
        BundledModels.install(spec,f,{error("Lean update has no asset")},{Long.MAX_VALUE})
        assertArrayEquals(bytes,f.readBytes())
        File(d,f.name+".verified").delete()
        BundledModels.install(spec,f,{error("Asset not needed after successful rehash")},{Long.MAX_VALUE})
        assertArrayEquals(bytes,f.readBytes())
        f.writeBytes(bytes.copyOf().also{it[10]=0});File(d,f.name+".verified").delete()
        try{BundledModels.install(spec,f,{error("Lean update has no asset")},{Long.MAX_VALUE});fail("accepted corrupt cache")}
        catch(_:IllegalStateException){}
        assertFalse(f.readBytes().contentEquals(bytes))
    }}
    @Test fun changedFileInvalidatesMarker(){withDir{ d ->
        val f=File(d,spec.fileName);var opens=0
        BundledModels.install(spec,f,{opens++;bytes.inputStream()},{Long.MAX_VALUE})
        val old=f.lastModified()
        f.writeBytes(bytes.copyOf().also{it[10]=0});assertTrue(f.setLastModified(old+5000))
        BundledModels.install(spec,f,{opens++;bytes.inputStream()},{Long.MAX_VALUE})
        assertArrayEquals(bytes,f.readBytes());assertEquals(2,opens)
    }}
    @Test fun rejectPartialAndCorrupt(){withDir{ d ->
        val f=File(d,spec.fileName)
        for(b in listOf(bytes.copyOf(20),bytes.copyOf().also{it[10]=0})){
            try{BundledModels.install(spec,f,{b.inputStream()},{Long.MAX_VALUE});fail("accepted bad file")}catch(_:IllegalArgumentException){}
            assertFalse(f.exists());assertTrue(d.listFiles()!!.isEmpty())
        }
    }}
    @Test fun refuseLowSpace(){withDir{d ->
        try{BundledModels.install(spec,File(d,spec.fileName),{error("must not open")},{0});fail()}catch(_:IllegalArgumentException){}
    }}
    @Test fun cancelRetainsImportedModel(){withDir{d ->
        val imported=File(d,"local-model.gguf");imported.writeText("user")
        var tick=0
        try{BundledModels.install(spec,File(d,spec.fileName),{bytes.inputStream()},{Long.MAX_VALUE},{if(++tick>=3)throw java.util.concurrent.CancellationException()});fail()}catch(_:java.util.concurrent.CancellationException){}
        assertEquals("user",imported.readText());assertEquals(1,d.listFiles()!!.size)
    }}
}
