package com.inzyhere.universalvideoextractor

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.util.Log

internal data class SharePayload(
    val url: String?,
    val mediaUris: List<Uri>,
    val sourcePackage: String?,
    val mimeType: String?,
    val diagnostics: String
)

/**
 * Inspects only content deliberately handed to Mobster through Android's share/open intents.
 * It does not inspect another app's private storage, clipboard, or network traffic.
 */
internal object SharePayloadInspector {
    private const val TAG = "MobsterShare"

    fun inspect(context: Context, intent: Intent, referrer: Uri?): SharePayload {
        val mime = intent.type
        val sender = referrer
            ?.takeIf { it.scheme.equals("android-app", true) }
            ?.host
            ?.takeIf { it.isNotBlank() }
            ?: intent.getStringExtra(Intent.EXTRA_REFERRER_NAME)
                ?.let { runCatching { Uri.parse(it) }.getOrNull() }
                ?.takeIf { it.scheme.equals("android-app", true) }
                ?.host

        val textParts = mutableListOf<String>()
        intent.dataString?.let(textParts::add)
        intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()?.let(textParts::add)
        intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString()?.let(textParts::add)
        intent.getCharSequenceExtra("android.intent.extra.HTML_TEXT")?.toString()?.let(textParts::add)

        val uris = linkedSetOf<Uri>()
        fun addMediaUri(uri: Uri?) {
            if (uri == null || !uri.scheme.equals("content", true)) return
            val actualMime = runCatching { context.contentResolver.getType(uri) }.getOrNull()
            val effectiveMime = actualMime ?: mime
            if (effectiveMime?.substringBefore('/')?.let { it in setOf("video", "audio", "image") } == true) {
                uris += uri
            }
        }

        // Some share targets put a web link in EXTRA_STREAM instead of EXTRA_TEXT.
        // Treat web URIs as links and content URIs as explicitly shared media.
        fun addSharedUri(uri: Uri?) {
            if (uri == null) return
            when (uri.scheme?.lowercase()) {
                "http", "https" -> textParts += uri.toString()
                "content" -> addMediaUri(uri)
            }
        }

        when (intent.action) {
            Intent.ACTION_SEND -> {
                runCatching { intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM) }
                    .getOrNull()?.let(::addSharedUri)
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                val streams = if (Build.VERSION.SDK_INT >= 33) {
                    runCatching {
                        intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
                    }.getOrNull()
                } else {
                    @Suppress("DEPRECATION")
                    runCatching { intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM) }.getOrNull()
                }
                streams.orEmpty().forEach(::addSharedUri)
            }
        }

        intent.clipData?.let { clip ->
            for (index in 0 until clip.itemCount) {
                val item = clip.getItemAt(index)
                item.text?.toString()?.let(textParts::add)
                item.htmlText?.let(textParts::add)
                item.uri?.let { uri ->
                    if (uri.scheme.equals("http", true) || uri.scheme.equals("https", true)) {
                        textParts += uri.toString()
                    } else {
                        addMediaUri(uri)
                    }
                }
            }
        }
        if (intent.action == Intent.ACTION_VIEW) addMediaUri(intent.data)

        val rawUrl = Regex("https?://[^\\s\\\"'<>]+", RegexOption.IGNORE_CASE)
            .find(textParts.joinToString(" "))?.value
        val cleanedUrl = rawUrl
            ?.replace("&amp;", "&")
            ?.trimEnd('.', ',', ';', ')', ']', '}', '>')
            ?.takeIf { candidate ->
                runCatching {
                    val parsed = Uri.parse(candidate)
                    (parsed.scheme.equals("http", true) || parsed.scheme.equals("https", true)) &&
                        !parsed.host.isNullOrBlank()
                }.getOrDefault(false)
            }

        val urlHost = cleanedUrl?.let { runCatching { Uri.parse(it).host }.getOrNull() }
        val uriTypes = uris.map { uri ->
            runCatching { context.contentResolver.getType(uri) }.getOrNull() ?: mime ?: "unknown"
        }.distinct()
        val report = buildString {
            append("action=").append(intent.action ?: "none")
            append("; mime=").append(mime ?: "none")
            append("; sender=").append(sender ?: "unknown")
            append("; url=").append(urlHost ?: "none")
            append("; mediaUris=").append(uris.size)
            append("; mediaTypes=").append(uriTypes.joinToString(",").ifBlank { "none" })
        }
        Log.i(TAG, report)
        return SharePayload(cleanedUrl, uris.toList(), sender, mime, report)
    }
}
