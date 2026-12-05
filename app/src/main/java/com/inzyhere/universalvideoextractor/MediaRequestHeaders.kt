package com.inzyhere.universalvideoextractor

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Carries sanitized page/request context into public extraction and playback.
 * Browser cookies are excluded from public extraction. An explicitly user-started
 * browser download may retain its optional session cookie, encrypted at rest with
 * an Android Keystore AES-GCM key and decrypted only inside that download worker.
 * Cookies are never placed in WorkManager input data, plain-text files or
 * cloud-synced records. Authorization, proxy credentials and arbitrary headers
 * are never forwarded.
 */
object MediaRequestHeaders {
    private const val KEY_ALIAS = "mobster_media_request_cookie_v1"
    private const val COOKIE_FILE = "request_cookies.enc"

    private val canonicalNames = mapOf(
        "user-agent" to "User-Agent",
        "referer" to "Referer",
        "origin" to "Origin",
        "accept" to "Accept",
        "accept-language" to "Accept-Language",
        "cookie" to "Cookie"
    )

    fun fromMap(
        headers: Map<String, String>,
        fallbackReferer: String? = null,
        fallbackUserAgent: String? = null
    ): String {
        val safe = JSONObject()
        headers.forEach { (rawName, rawValue) ->
            val canonical = canonicalNames[rawName.trim().lowercase()] ?: return@forEach
            putSafe(safe, canonical, rawValue)
        }
        if (!safe.has("Referer")) {
            fallbackReferer?.takeIf(::isHttpUrl)?.let { putSafe(safe, "Referer", it) }
        }
        if (!safe.has("User-Agent")) {
            fallbackUserAgent?.let { putSafe(safe, "User-Agent", it) }
        }
        return if (safe.length() == 0) "" else safe.toString()
    }

    /** Remove secrets before placing headers in WorkManager metadata or ordinary files. */
    fun sanitizeJson(
        raw: String?,
        fallbackReferer: String? = null,
        fallbackUserAgent: String? = null
    ): String {
        if (raw.isNullOrBlank()) {
            return fromMap(emptyMap(), fallbackReferer, fallbackUserAgent)
        }
        val parsed = runCatching { JSONObject(raw) }.getOrNull()
            ?: return fromMap(emptyMap(), fallbackReferer, fallbackUserAgent)
        val headers = linkedMapOf<String, String>()
        val keys = parsed.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            if (key.equals("cookie", ignoreCase = true)) continue
            headers[key] = parsed.optString(key, "")
        }
        return fromMap(headers, fallbackReferer, fallbackUserAgent)
    }

    /**
     * Persist ordinary headers as JSON and cookies as an AES-GCM encrypted
     * sibling file. The Android Keystore key is non-exportable.
     */
    fun persist(jobDirectory: File, rawJson: String?): String? {
        val safeHeaders = sanitizeJson(rawJson)
        val raw = runCatching { JSONObject(rawJson ?: "{}") }.getOrNull() ?: JSONObject()
        val cookie = raw.optString("Cookie", raw.optString("cookie", ""))
            .takeIf { it.isNotBlank() && it.length <= 4096 && !it.contains('\r') && !it.contains('\n') }
            .orEmpty()
        if ((safeHeaders.isBlank() || safeHeaders == "{}") && cookie.isBlank()) return null

        return runCatching {
            if (!jobDirectory.exists() && !jobDirectory.mkdirs()) {
                throw IllegalStateException("Could not create download job directory.")
            }
            val target = File(jobDirectory, "request_headers.json")
            writeAtomically(target, safeHeaders.ifBlank { "{}" }.toByteArray(Charsets.UTF_8))
            val encryptedCookie = File(jobDirectory, COOKIE_FILE)
            if (cookie.isNotBlank()) {
                writeAtomically(encryptedCookie, encrypt(cookie))
            } else {
                encryptedCookie.delete()
            }
            target.absolutePath
        }.getOrNull()
    }

    /** Read safe headers and decrypt the optional browser cookie for this worker only. */
    fun readPersisted(headerFile: File?): String {
        if (headerFile == null || !headerFile.isFile) return "{}"
        val result = runCatching { JSONObject(headerFile.readText(Charsets.UTF_8)) }.getOrElse { JSONObject() }
        val encryptedCookie = File(headerFile.parentFile, COOKIE_FILE)
        if (encryptedCookie.isFile) {
            runCatching { decrypt(encryptedCookie.readBytes()) }
                .getOrNull()
                ?.takeIf { it.isNotBlank() }
                ?.let { result.put("Cookie", it) }
        }
        return result.toString()
    }

    /** Remove both the plain, non-secret headers and encrypted cookie material. */
    fun deletePersisted(headerFile: File?) {
        if (headerFile == null) return
        headerFile.delete()
        File(headerFile.parentFile, COOKIE_FILE).delete()
    }

    private fun keystoreKey(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build()
        )
        return generator.generateKey()
    }

    private fun encrypt(value: String): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, keystoreKey())
        val iv = cipher.iv
        val encrypted = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        return iv + encrypted
    }

    private fun decrypt(payload: ByteArray): String {
        require(payload.size > 12) { "Encrypted cookie payload is truncated" }
        val iv = payload.copyOfRange(0, 12)
        val encrypted = payload.copyOfRange(12, payload.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, keystoreKey(), GCMParameterSpec(128, iv))
        return String(cipher.doFinal(encrypted), Charsets.UTF_8)
    }

    private fun writeAtomically(target: File, bytes: ByteArray) {
        val temporary = File(target.parentFile, target.name + ".tmp")
        FileOutputStream(temporary).use { stream ->
            stream.write(bytes)
            stream.fd.sync()
        }
        if (target.exists() && !target.delete()) throw IllegalStateException("Unable to replace ${target.name}")
        if (!temporary.renameTo(target)) throw IllegalStateException("Unable to commit ${target.name}")
    }

    private fun putSafe(target: JSONObject, name: String, rawValue: String?) {
        val value = rawValue?.trim().orEmpty()
        if (value.isBlank() || value.length > 4096) return
        if (value.contains('\r') || value.contains('\n')) return
        target.put(name, value)
    }

    private fun isHttpUrl(value: String): Boolean {
        val uri = runCatching { java.net.URI(value) }.getOrNull() ?: return false
        return (uri.scheme.equals("https", true) || uri.scheme.equals("http", true)) &&
            !uri.host.isNullOrBlank()
    }
}
