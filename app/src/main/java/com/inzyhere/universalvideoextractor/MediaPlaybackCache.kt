package com.inzyhere.universalvideoextractor

import android.content.Context
import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheKeyFactory
import androidx.media3.datasource.DataSpec
import android.util.Log
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.cronet.CronetDataSource
import androidx.media3.datasource.cronet.CronetUtil
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import java.io.File
import java.io.IOException
import java.util.ArrayDeque
import java.security.MessageDigest
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import org.chromium.net.CronetEngine

/**
 * Measures the time spent opening an upstream HTTP resource. This includes
 * connection establishment and waiting for response headers; it is NOT pure
 * server TTFB and excludes the subsequent body-transfer duration.
 */
@OptIn(UnstableApi::class)
private object MobsterDeliveryLatencyMetrics {
    private const val WINDOW_SIZE = 64
    private const val MAX_TRACKED_HOSTS = 32

    private data class HostWindow(
        val samplesMs: ArrayDeque<Long> = ArrayDeque(),
        var requestCount: Long = 0L,
        var failureCount: Long = 0L
    )

    // Keep independent windows per upstream host. A global percentile labelled
    // with the current host hides provider-specific latency and leads to bad
    // routing decisions.
    private val hosts = object : LinkedHashMap<String, HostWindow>(
        MAX_TRACKED_HOSTS, 0.75f, true
    ) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, HostWindow>?): Boolean =
            size > MAX_TRACKED_HOSTS
    }

    @Synchronized
    fun record(uri: Uri, durationMs: Long, succeeded: Boolean) {
        if (uri.scheme != "http" && uri.scheme != "https") return
        val host = uri.host?.lowercase()?.takeIf { it.isNotBlank() } ?: "unknown"
        val window = hosts.getOrPut(host) { HostWindow() }
        window.requestCount += 1L
        if (!succeeded) window.failureCount += 1L
        if (succeeded) {
            window.samplesMs.addLast(durationMs.coerceAtLeast(0L))
            while (window.samplesMs.size > WINDOW_SIZE) window.samplesMs.removeFirst()
        }

        // Emit every failure and one compact snapshot per eight requests for
        // this host. Never log paths, query strings, signed URLs or headers.
        if (!succeeded || window.requestCount % 8L == 0L) {
            val sorted = window.samplesMs.sorted()
            val p50Index = (kotlin.math.ceil(sorted.size * 0.50).toInt() - 1)
                .coerceIn(0, (sorted.size - 1).coerceAtLeast(0))
            val p95Index = (kotlin.math.ceil(sorted.size * 0.95).toInt() - 1)
                .coerceIn(0, (sorted.size - 1).coerceAtLeast(0))
            val p50 = sorted.getOrNull(p50Index) ?: -1L
            val p95 = sorted.getOrNull(p95Index) ?: -1L
            Log.i(
                "MobsterPlaybackMetrics",
                "upstream_open_ms=$durationMs success=$succeeded host=$host " +
                    "host_requests=${window.requestCount} host_samples=${sorted.size} " +
                    "host_p50_ms=$p50 host_p95_ms=$p95 host_failures=${window.failureCount}"
            )
        }
    }
}

@OptIn(UnstableApi::class)
private class MeasuringDataSourceFactory(
    private val upstreamFactory: DataSource.Factory
) : DataSource.Factory {
    override fun createDataSource(): DataSource =
        MeasuringDataSource(upstreamFactory.createDataSource())
}

@OptIn(UnstableApi::class)
private class MeasuringDataSource(
    private val upstream: DataSource
) : DataSource {
    override fun addTransferListener(transferListener: androidx.media3.datasource.TransferListener) {
        upstream.addTransferListener(transferListener)
    }

    @Throws(IOException::class)
    override fun open(dataSpec: DataSpec): Long {
        val startedAt = android.os.SystemClock.elapsedRealtime()
        return try {
            upstream.open(dataSpec).also {
                MobsterDeliveryLatencyMetrics.record(
                    dataSpec.uri,
                    android.os.SystemClock.elapsedRealtime() - startedAt,
                    true
                )
            }
        } catch (error: IOException) {
            MobsterDeliveryLatencyMetrics.record(
                dataSpec.uri,
                android.os.SystemClock.elapsedRealtime() - startedAt,
                false
            )
            throw error
        }
    }

    @Throws(IOException::class)
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        upstream.read(buffer, offset, length)

    override fun getUri(): Uri? = upstream.uri

    override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders

    @Throws(IOException::class)
    override fun close() = upstream.close()
}

/**
 * Keeps mutable HLS/DASH playlists out of the disk cache. A playlist is control
 * metadata that must be refreshed by the manifest tracker; caching it like a
 * media segment can pin playback to a stale live window. Media segments and
 * progressive resources continue through the bounded shared cache.
 *
 * This intentionally bypasses only recognizable manifest paths. Providers that
 * hide manifests behind extensionless URLs still require content-type-aware
 * handling in a later resolver/source layer.
 */
@OptIn(UnstableApi::class)
private class ManifestAwareDataSourceFactory(
    private val manifestFactory: DataSource.Factory,
    private val cachedFactory: DataSource.Factory
) : DataSource.Factory {
    override fun createDataSource(): DataSource =
        ManifestAwareDataSource(manifestFactory, cachedFactory)
}

@OptIn(UnstableApi::class)
private class ManifestAwareDataSource(
    private val manifestFactory: DataSource.Factory,
    private val cachedFactory: DataSource.Factory
) : DataSource {
    private val transferListeners = mutableListOf<androidx.media3.datasource.TransferListener>()
    private var active: DataSource? = null

    override fun addTransferListener(transferListener: androidx.media3.datasource.TransferListener) {
        transferListeners += transferListener
        active?.addTransferListener(transferListener)
    }

    @Throws(IOException::class)
    override fun open(dataSpec: DataSpec): Long {
        val path = dataSpec.uri.path.orEmpty().substringAfterLast('/').lowercase()
        val normalizedPath = dataSpec.uri.path.orEmpty().lowercase()
        val queryParameters = dataSpec.uri.queryParameterNames.associate { name ->
            name.lowercase() to dataSpec.uri.getQueryParameter(name).orEmpty().lowercase()
        }
        val queryHints = queryParameters.filterKeys {
            it in setOf("format", "type", "mime", "protocol", "manifest_type")
        }.values
        val hasManifestQuery = queryParameters.keys.any {
            it in setOf("manifest", "playlist", "manifest_url", "playlist_url")
        } || queryHints.any {
            it == "hls" || it == "mpd" || it.contains("m3u8") ||
                it.contains("mpegurl") || it.contains("dash")
        }
        val isManifest = path.endsWith(".m3u8") || path.endsWith(".mpd") ||
            path.endsWith(".m3u") || path in setOf("manifest", "playlist", "master", "index") ||
            normalizedPath.endsWith("/manifest") || normalizedPath.endsWith("/playlist") ||
            hasManifestQuery
        val selected = (if (isManifest) manifestFactory else cachedFactory).createDataSource()
        transferListeners.forEach(selected::addTransferListener)
        active = selected
        return selected.open(dataSpec)
    }

    @Throws(IOException::class)
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        requireNotNull(active) { "DataSource must be opened before reading" }
            .read(buffer, offset, length)

    override fun getUri(): Uri? = active?.uri

    override fun getResponseHeaders(): Map<String, List<String>> =
        active?.responseHeaders ?: emptyMap()

    @Throws(IOException::class)
    override fun close() {
        val current = active
        active = null
        current?.close()
    }
}

/**
 * Shared bounded playback cache. The full player and Shorts reuse recently viewed
 * media segments without keeping entire videos in memory.
 *
 * VidMate's player uses a Cronet-backed Media3 datasource. Mobster mirrors that
 * transport option without requiring an embedded Cronet binary: use an installed,
 * non-fallback Cronet provider when Android can supply one, otherwise keep the
 * smaller DefaultHttpDataSource path.
 */
@OptIn(UnstableApi::class)
object MediaPlaybackCache {
    private const val MAX_CACHE_BYTES = 256L * 1024L * 1024L
    /**
     * Default headers are configured on the upstream factory, not copied into
     * DataSpec.httpRequestHeaders. Include them here as well as per-request
     * overrides; otherwise the same URL requested with different authorization,
     * cookies or referer context can collide in the shared disk cache.
     *
     * Only the digest is stored as the cache key—never the raw header values.
     */
    private fun cacheKeyFactory(defaultHeaders: Map<String, String>): CacheKeyFactory {
        val normalizedDefaults = java.util.TreeMap<String, String>(String.CASE_INSENSITIVE_ORDER)
            .apply { putAll(defaultHeaders) }
        return object : CacheKeyFactory {
            override fun buildCacheKey(dataSpec: DataSpec): String {
                val mergedHeaders = java.util.TreeMap<String, String>(String.CASE_INSENSITIVE_ORDER)
                    .apply {
                        putAll(normalizedDefaults)
                        putAll(dataSpec.httpRequestHeaders)
                    }
                val headers = mergedHeaders.entries
                    .sortedBy { it.key.lowercase() }
                    .joinToString("\n") { "${it.key.lowercase()}:${it.value}" }
                val base = dataSpec.key ?: dataSpec.uri.toString()
                val digest = MessageDigest.getInstance("SHA-256")
                    .digest((base + "\u0000" + headers).toByteArray(Charsets.UTF_8))
                return "mobster:" + digest.joinToString("") { "%02x".format(it) }
            }
        }
    }
    @Volatile private var instance: SimpleCache? = null
    @Volatile private var sharedCronetEngine: CronetEngine? = null
    private val cronetExecutor: ExecutorService by lazy {
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "mobster-cronet-callbacks").apply { isDaemon = true }
        }
    }

    private fun cache(context: Context): SimpleCache {
        instance?.let { return it }
        return synchronized(this) {
            instance ?: SimpleCache(
                File(context.applicationContext.cacheDir, "mobster_media"),
                LeastRecentlyUsedCacheEvictor(MAX_CACHE_BYTES),
                StandaloneDatabaseProvider(context.applicationContext)
            ).also {
                instance = it
                Log.i("MobsterPlaybackMetrics", "media_cache_initialized max_bytes=$MAX_CACHE_BYTES")
            }
        }
    }

    /**
     * Returns null when no suitable Cronet provider is installed. CronetUtil
     * deliberately excludes Java/fallback providers; in that case Media3's
     * DefaultHttpDataSource is more efficient and remains the safe baseline.
     */
    private fun cronetEngine(context: Context): CronetEngine? {
        sharedCronetEngine?.let { return it }
        return synchronized(this) {
            sharedCronetEngine ?: runCatching {
                CronetUtil.buildCronetEngine(context.applicationContext, null, true)
            }.getOrNull()?.also { sharedCronetEngine = it }
        }
    }

    private fun httpFactory(context: Context, headers: Map<String, String>): HttpDataSource.Factory {
        val engine = cronetEngine(context)
        if (engine != null) {
            return runCatching {
                CronetDataSource.Factory(engine, cronetExecutor)
                    .setDefaultRequestProperties(headers)
                    .setConnectionTimeoutMs(5_000)
                    .setReadTimeoutMs(12_000)
                    .setHandleSetCookieRequests(true)
            }.getOrElse {
                DefaultHttpDataSource.Factory()
                    .setConnectTimeoutMs(5_000)
                    .setReadTimeoutMs(12_000)
                    .setAllowCrossProtocolRedirects(true)
                    .setDefaultRequestProperties(headers)
            }
        }
        return DefaultHttpDataSource.Factory()
            .setConnectTimeoutMs(5_000)
            .setReadTimeoutMs(12_000)
            .setAllowCrossProtocolRedirects(true)
            .setDefaultRequestProperties(headers)
    }

    fun dataSourceFactory(context: Context, headers: Map<String, String> = emptyMap()): DataSource.Factory {
        val upstream = DefaultDataSource.Factory(
            context.applicationContext,
            httpFactory(context.applicationContext, headers)
        )
        val measuredUpstream = MeasuringDataSourceFactory(upstream)
        val cachedMedia = CacheDataSource.Factory()
            .setCache(cache(context))
            .setCacheKeyFactory(cacheKeyFactory(headers))
            .setUpstreamDataSourceFactory(measuredUpstream)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
            .setEventListener(object : CacheDataSource.EventListener {
                override fun onCachedBytesRead(cacheSizeBytes: Long, cachedBytesRead: Long) {
                    Log.d(
                        "MobsterPlaybackMetrics",
                        "media_cache_hit bytes=$cachedBytesRead cache_bytes=$cacheSizeBytes"
                    )
                }

                override fun onCacheIgnored(reason: Int) {
                    Log.w("MobsterPlaybackMetrics", "media_cache_ignored reason=$reason")
                }
            })
        return ManifestAwareDataSourceFactory(measuredUpstream, cachedMedia)
    }

    fun mediaSourceFactory(context: Context, headers: Map<String, String> = emptyMap()) =
        DefaultMediaSourceFactory(dataSourceFactory(context, headers))
}
