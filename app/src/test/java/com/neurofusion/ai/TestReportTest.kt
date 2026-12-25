package com.neurofusion.ai
import org.json.JSONObject
import org.junit.Test
import org.junit.Assert.*
import java.nio.file.Files
import java.io.File

class TestReportTest {
    @Test fun explicitCasesUniqueAndFixed(){
        assertEquals(4,TestReport.cases.size)
        assertEquals(4,TestReport.cases.map{it.id}.toSet().size)
        assertTrue(TestReport.cases.all{it.prompt.isNotBlank() && it.expected!=null})
    }
    @Test fun boundedAnswer(){val j=TestReport.answerFields("x".repeat(TestReport.ANSWER_LIMIT+1));assertEquals(TestReport.ANSWER_LIMIT,j.getString("answer").length);assertTrue(j.getBoolean("answer_truncated"))}
    @Test fun nonfiniteMissing(){assertEquals(JSONObject.NULL,TestReport.finite(Double.NaN))}
    @Test fun persistedBoundedAndClear(){
        val d=Files.createTempDirectory("nf-test").toFile()
        try{
            val r=TestReport(d);assertNull(r.export())
            for(i in 0..15)r.record(JSONObject().put("case_id",i))
            val rows=JSONObject(TestReport(d).export()!!).getJSONArray("rows")
            assertEquals(12,rows.length());assertEquals(4,rows.getJSONObject(0).getInt("case_id"))
            r.clear();assertNull(r.export())
        }finally{d.deleteRecursively()}
    }
    @Test fun digestChangesAfterImport(){
        val d=Files.createTempDirectory("nf-test").toFile()
        try{
            val model=File(d,"m");model.writeText("a")
            val r=TestReport(d); val a=r.identity(model)
            assertEquals("ca978112ca1bbdcafac231b39a23dc4da786eff8147c4e72b9807785afee48bb",a.sha256)
            assertEquals(a,r.identity(model))
            model.writeText("b");r.invalidate();assertNotEquals(a.sha256,r.identity(model).sha256)
        }finally{d.deleteRecursively()}
    }
}
