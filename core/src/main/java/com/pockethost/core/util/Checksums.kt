package com.pockethost.core.util

import java.io.File
import java.security.MessageDigest

/** File digests for verifying downloads against published hashes. */
object Checksums {

    /** Lower-case hex digest of [file]; [algorithm] e.g. "SHA-256", "SHA-1", "MD5". */
    fun hex(file: File, algorithm: String): String {
        val md = MessageDigest.getInstance(algorithm)
        file.inputStream().buffered(64 * 1024).use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    /** True when [file] hashes to [expectedHex] (case-insensitive). */
    fun matches(file: File, algorithm: String, expectedHex: String): Boolean =
        hex(file, algorithm).equals(expectedHex.trim(), ignoreCase = true)

    /**
     * Finds the hash for [fileName] in a `SHA256SUMS`-style listing
     * (`<hex> *name` or `<hex>  name` per line). Null when absent.
     */
    fun findInSumsFile(sums: String, fileName: String): String? =
        sums.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .mapNotNull { line ->
                val parts = line.split(Regex("\\s+"), limit = 2)
                if (parts.size == 2 && parts[1].trimStart('*') == fileName) parts[0] else null
            }
            .firstOrNull()
}
