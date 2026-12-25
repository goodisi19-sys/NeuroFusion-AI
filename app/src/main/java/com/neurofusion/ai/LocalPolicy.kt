package com.neurofusion.ai
object LocalPolicy {
    const val CONTEXT = 2048
    const val MAX_OUTPUT = 512
    const val MAX_BYTES = 8L * 1024 * 1024 * 1024
    const val RESERVE_BYTES = 512L * 1024 * 1024
    fun route() = "cpu"
    fun validMagic(bytes: ByteArray) = bytes.size == 4 && bytes.contentEquals(byteArrayOf(71,71,85,70))
    fun canCopy(size: Long, usable: Long): Boolean =
        size > 0 && size <= MAX_BYTES && usable >= RESERVE_BYTES && size <= usable - RESERVE_BYTES
    fun canGenerate(ready: Boolean, busy: Boolean, chars: Int, thermal: Int): Boolean =
        ready && !busy && chars in 1..1600 && thermal < 3
}
