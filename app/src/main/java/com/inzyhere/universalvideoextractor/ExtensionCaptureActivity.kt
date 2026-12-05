package com.inzyhere.universalvideoextractor

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity

/**
 * Entry point used by the optional Firefox WebExtension.
 * The extension opens it only after the user explicitly chooses Analyze in Mobster.
 */
class ExtensionCaptureActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val incoming = intent?.data
        val pageUrl = incoming?.getQueryParameter("url")?.takeIf(::isHttpUrl)
        val mediaUrl = incoming?.getQueryParameter("media")?.takeIf(::isHttpUrl)
        val title = incoming?.getQueryParameter("title")
            ?.replace(Regex("\\s+"), " ")
            ?.take(180)
            .orEmpty()

        if (pageUrl == null && mediaUrl == null) {
            finish()
            return
        }

        startActivity(Intent(this, SearchActivity::class.java).apply {
            putExtra(SearchActivity.EXTRA_ANALYZE_URL, pageUrl ?: mediaUrl)
            putExtra(SearchActivity.EXTRA_MEDIA_URL, mediaUrl)
            putExtra(SearchActivity.EXTRA_TITLE, title)
            putExtra(SearchActivity.EXTRA_SOURCE_KIND, "browser_extension")
        })
        finish()
    }

    private fun isHttpUrl(value: String): Boolean {
        val uri = runCatching { Uri.parse(value) }.getOrNull() ?: return false
        return (uri.scheme.equals("https", true) || uri.scheme.equals("http", true)) &&
            !uri.host.isNullOrBlank()
    }
}
