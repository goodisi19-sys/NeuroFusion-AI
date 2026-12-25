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
    @Test fun validInstallAndReuse(){withDir{ d ->
        val f=File(d,spec.fileName);var opens=0
        repeat(2){BundledModels.install(spec,f,{opens++;bytes.inputStream()},{Long.MAX_VALUE})}
        assertArrayEquals(bytes,f.readBytes());assertEquals(1,opens)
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
