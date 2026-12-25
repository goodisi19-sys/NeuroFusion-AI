package com.neurofusion.ai

import android.content.Context
import android.content.pm.PackageManager
import java.io.FilterInputStream
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream

/** No access to account/settings or private files. Only the exact public asset of the
 * specifically trusted predecessor, or the document the user selected. BundledModels.install
 * independently verifies every byte before making a private cached GGUF visible to inference.
 */
object LegacyModelSource {
    const val OLD_PACKAGE = "com.neurofusion.ai"
    const val OLD_CERT_SHA256 = "7c7276b22a6168ea3d7c381f39acb7c9c7cb78ebd32d697c934c1e082079532f"
    private const val SCAN_LIMIT = 256L * 1024 * 1024
    private fun digest(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it.toInt() and 255) }

    internal fun trustedCertificate(digests: List<String>) = digests.size == 1 && digests.single() == OLD_CERT_SHA256

    @Suppress("DEPRECATION")
    fun openInstalled(context: Context, spec: BundledModel): InputStream {
        require(context.packageName != OLD_PACKAGE) { "Не используется в старой версии приложения." }
        val info = context.packageManager.getPackageInfo(OLD_PACKAGE, PackageManager.GET_SIGNING_CERTIFICATES)
        val signatures = info.signingInfo?.apkContentsSigners?.map { digest(it.toByteArray()) }.orEmpty()
        require(trustedCertificate(signatures)) { "Подпись старого приложения не совпадает. Выберите сохранённый APK." }
        // Zero flags: never include old executable code or ignore security.
        val old = context.createPackageContext(OLD_PACKAGE, 0)
        val fd = old.assets.openFd(spec.asset)
        try {
            require(fd.length == spec.bytes) { "Размер модели в старом APK не совпадает." }
            return fd.createInputStream()
        } catch (e: Throwable) { fd.close(); throw e }
    }

    fun available(context: Context, spec: BundledModel): Boolean =
        runCatching { openInstalled(context, spec).use { true } }.getOrDefault(false)

    /** No extraction of any APK entries except the pinned model. ZIP local entries are streamed
     * from SAF; unrelated entries are only skipped under both raw and inflated scan bounds.
     * The selected APK is treated as untrusted; its code, manifest and cert are not installed.
     * Accept only exact uncompressed asset length, then BundledModels.install checks SHA and magic.
     * Closing the returned stream closes the original content stream.
     */
    internal fun openApkAsset(
        input: InputStream, spec: BundledModel, checkpoint: () -> Unit = {},
        scanLimit: Long = SCAN_LIMIT, entryLimit: Int = 4096
    ): InputStream {
        require(scanLimit > 0 && entryLimit > 0 && spec.bytes > 24)
        val bound = object : FilterInputStream(input) {
            var raw = 0L
            var limit = scanLimit
            private fun charge(n: Int) { if (n > 0) { raw += n; require(raw <= limit) { "APK превышает предел безопасного чтения." } } }
            override fun read(): Int {
                checkpoint()
                val value = super.read()
                if (value >= 0) charge(1)
                return value
            }
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                checkpoint()
                val n = super.read(b, off, len)
                charge(n)
                return n
            }
        }
        val zip = ZipInputStream(bound)
        try {
            val expected = "assets/"+spec.asset
            val skipBuffer = ByteArray(64*1024)
            var inflated = 0L
            repeat(entryLimit) {
                checkpoint()
                val entry = zip.nextEntry ?: error("В выбранном APK нет нужной модели.")
                if (entry.name == expected) {
                    require(!entry.isDirectory && entry.method == ZipEntry.STORED &&
                        entry.size == spec.bytes && entry.compressedSize == spec.bytes) {
                        "APK должен содержать исходную несжатую модель нужного размера."
                    }
                    bound.limit = scanLimit + spec.bytes + 65536
                    return zip
                }
                while (true) {
                    checkpoint()
                    val n = zip.read(skipBuffer)
                    if (n < 0) break
                    inflated += n
                    require(inflated <= scanLimit) { "APK превышает предел поиска модели." }
                }
                zip.closeEntry()
            }
            error("APK содержит слишком много записей.")
        } catch (e: Throwable) { zip.close(); throw e }
    }
}
