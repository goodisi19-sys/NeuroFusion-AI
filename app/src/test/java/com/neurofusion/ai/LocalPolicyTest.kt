package com.neurofusion.ai
import org.junit.Test
import org.junit.Assert.*
class LocalPolicyTest {
 @Test fun offlineRouteAndLifecycle() {
  assertEquals("cpu", LocalPolicy.route())
  assertFalse(LocalPolicy.canGenerate(false,false,4,0))
  assertFalse(LocalPolicy.canGenerate(true,true,4,0))
  assertFalse(LocalPolicy.canGenerate(true,false,0,0))
  assertFalse(LocalPolicy.canGenerate(true,false,4,3))
  assertTrue(LocalPolicy.canGenerate(true,false,4,2))
 }
 @Test fun gpuEvidence(){
  assertEquals("GPUOpenCL",LocalPolicy.route("gpu"))
  assertThrows(IllegalStateException::class.java){LocalPolicy.route("npu")}
  assertTrue(LocalPolicy.gpuProof(longArrayOf(3,2,1),longArrayOf(10,4,2)))
  assertFalse(LocalPolicy.gpuProof(longArrayOf(-1,0,0),longArrayOf(2,2,2)))
  assertFalse(LocalPolicy.gpuProof(longArrayOf(0,0,0),longArrayOf(2,0,1)))
  assertFalse(LocalPolicy.gpuProof(longArrayOf(0,0,0),longArrayOf(2,2,0)))
 }
 @Test fun ramAdmission(){
  val free=3619397632L
  assertTrue(LocalPolicy.canLoad(1210000000L,free))
  assertFalse(LocalPolicy.canLoad(2380000000L,free))
  assertFalse(LocalPolicy.canLoad(0L,Long.MAX_VALUE))
  assertFalse(LocalPolicy.canLoad(500000L,100000L))
 }
 @Test fun storageAndMagic() {
   assertTrue(LocalPolicy.validMagic(byteArrayOf(71,71,85,70)))
   assertFalse(LocalPolicy.validMagic(byteArrayOf(80,75,3,4)))
   assertFalse(LocalPolicy.validMagic(byteArrayOf(71)))
   assertFalse(LocalPolicy.canCopy(-1,Long.MAX_VALUE))
   assertFalse(LocalPolicy.canCopy(1,LocalPolicy.RESERVE_BYTES))
   assertTrue(LocalPolicy.canCopy(1,LocalPolicy.RESERVE_BYTES+1))
   assertFalse(LocalPolicy.canCopy(LocalPolicy.MAX_BYTES+1,Long.MAX_VALUE))
 }
}
