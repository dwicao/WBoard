package com.wboard.ime.download

import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Shared verified-download primitives for the updater and the Whisper
 * model manager: redirect-following GET streaming plus SHA-256 file
 * verification. (This logic used to exist twice, with subtly different
 * redirect limits and timeouts.)
 */
object VerifiedDownloader {

    fun sha256Matches(file: File, expectedHex: String): Boolean {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buf)
                if (read <= 0) break
                digest.update(buf, 0, read)
            }
        }
        val actual = digest.digest().joinToString("") { "%02x".format(it) }
        return actual.equals(expectedHex.trim(), ignoreCase = true)
    }

    fun <T> stream(
        url: String,
        userAgent: String,
        read: (InputStream, Long) -> T
    ): T {
        var address = url
        repeat(MAX_REDIRECTS) {
            val conn = (URL(address).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = true
                connectTimeout = 20_000
                readTimeout = 30_000
                requestMethod = "GET"
                setRequestProperty("User-Agent", userAgent)
            }
            val code = conn.responseCode
            if (code in 300..399) {
                val next = conn.getHeaderField("Location")
                conn.disconnect()
                if (next.isNullOrBlank()) throw IllegalStateException("Empty redirect Location")
                address = if (next.startsWith("http")) next else URL(URL(address), next).toString()
            } else {
                try {
                    if (code !in 200..299) {
                        throw IllegalStateException("HTTP $code")
                    }
                    return conn.inputStream.use { input -> read(input, conn.contentLengthLong) }
                } finally {
                    conn.disconnect()
                }
            }
        }
        throw IllegalStateException("Too many redirects")
    }

    private const val MAX_REDIRECTS = 8
}
