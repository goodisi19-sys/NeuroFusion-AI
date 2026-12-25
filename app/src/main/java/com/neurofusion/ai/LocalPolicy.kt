package com.neurofusion.ai
object LocalPolicy {
    const val CONTEXT = 2048
    const val MAX_OUTPUT = 512
    const val MAX_BYTES = 8L * 1024 * 1024 * 1024
    const val RESERVE_BYTES = 512L * 1024 * 1024
    const val RAM_HEADROOM = 1280L * 1024 * 1024 // 1GiB reserve + 256MiB minimum context estimate
    fun canLoad(modelBytes:Long, available:Long) = modelBytes>24 && available>=RAM_HEADROOM && modelBytes<=available-RAM_HEADROOM
    fun route() = "cpu"
    fun route(request:String):String = when(request){"cpu"->"cpu";"gpu"->"GPUOpenCL";else->error("NPU runtime not included")}
    fun gpuProof(before:LongArray,after:LongArray):Boolean = before.size==3 && after.size==3 && before.indices.all{before[it]>=0 && after[it]>before[it]}
    fun validMagic(bytes: ByteArray) = bytes.size == 4 && bytes.contentEquals(byteArrayOf(71,71,85,70))
    fun canCopy(size: Long, usable: Long): Boolean =
        size > 0 && size <= MAX_BYTES && usable >= RESERVE_BYTES && size <= usable - RESERVE_BYTES
    fun canGenerate(ready: Boolean, busy: Boolean, chars: Int, thermal: Int): Boolean =
        ready && !busy && chars in 1..1600 && thermal < 3
}
