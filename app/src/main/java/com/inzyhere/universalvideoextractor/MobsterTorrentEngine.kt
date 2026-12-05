package com.inzyhere.universalvideoextractor

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.libtorrent4j.AddTorrentParams
import org.libtorrent4j.AlertListener
import org.libtorrent4j.SessionHandle
import org.libtorrent4j.SessionManager
import org.libtorrent4j.SessionParams
import org.libtorrent4j.Sha1Hash
import org.libtorrent4j.TorrentFlags
import org.libtorrent4j.TorrentHandle
import org.libtorrent4j.TorrentInfo
import org.libtorrent4j.Vectors
import org.libtorrent4j.alerts.AddTorrentAlert
import org.libtorrent4j.alerts.Alert
import org.libtorrent4j.alerts.AlertType
import org.libtorrent4j.alerts.MetadataReceivedAlert
import org.libtorrent4j.alerts.SaveResumeDataAlert
import org.libtorrent4j.alerts.SaveResumeDataFailedAlert
import org.libtorrent4j.swig.error_code
import org.libtorrent4j.swig.libtorrent
import org.libtorrent4j.swig.torrent_flags_t
import java.io.File
import java.io.FileOutputStream
import java.io.ByteArrayOutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

data class MobsterTorrentSnapshot(
    val id: String,
    val name: String,
    val progress: Float,
    val downloadedBytes: Long,
    val totalBytes: Long,
    val downloadBytesPerSecond: Int,
    val uploadBytesPerSecond: Int,
    val connectedPeers: Int,
    val connectedSeeds: Int,
    val paused: Boolean,
    val seeding: Boolean,
    val savePath: String
)

/**
 * Native BitTorrent engine.
 *
 * Libtorrent session state (DHT/settings) and per-torrent fast-resume data are
 * stored separately. Per-torrent resume data is what preserves verified pieces;
 * session state alone does not. All native session commands are serialized.
 */
object MobsterTorrentEngine {
    private const val PREFS = "mobster_torrent_engine"
    private const val KEY_TASKS = "magnet_tasks"
    private const val KEY_PAUSED = "paused_torrents"
    private const val KEY_SEQUENTIAL = "sequential_torrents"
    private const val RESUME_SUFFIX = ".resume"
    private const val TORRENT_FILE_PREFIX = "torrent-file:"
    private const val RESUME_INTERVAL_SECONDS = 45L
    private const val NETWORK_POLICY_POLL_SECONDS = 5L
    private const val SHUTDOWN_RESUME_TIMEOUT_SECONDS = 3L

    private val commands = Executors.newSingleThreadExecutor { r ->
        Thread(r, "mobster-torrent-commands").apply { isDaemon = true }
    }
    private val ticker = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "mobster-torrent-status").apply { isDaemon = true }
    }
    private val handles = ConcurrentHashMap<String, TorrentHandle>()
    private val pausedIds = ConcurrentHashMap.newKeySet<String>()
    private val magnets = ConcurrentHashMap<String, String>()
    private val sequentialIds = ConcurrentHashMap.newKeySet<String>()
    // Resume alerts arrive on libtorrent's alert thread. Serialize checkpoint
    // writes with task removal so a late alert cannot recreate a deleted task's
    // resume file after the removal command has already cleaned it up.
    private val resumeDataLock = Any()
    private val mutableDownloads = MutableStateFlow<List<MobsterTorrentSnapshot>>(emptyList())
    val downloads: StateFlow<List<MobsterTorrentSnapshot>> = mutableDownloads
    private val mutableHasSavedTasks = MutableStateFlow(false)
    val hasSavedTasks: StateFlow<Boolean> = mutableHasSavedTasks

    @Volatile private var session: SessionManager? = null
    @Volatile private var appContext: Context? = null
    @Volatile private var engineReady = false
    @Volatile private var tickerTask: ScheduledFuture<*>? = null
    @Volatile private var shutdownResumeLatch: CountDownLatch? = null
    @Volatile private var sessionPausedForNetworkPolicy = false
    @Volatile private var lastResumeCheckpointAt = 0L

    private val alerts = object : AlertListener {
        override fun types(): IntArray = intArrayOf(
            AlertType.ADD_TORRENT.swig(),
            AlertType.METADATA_RECEIVED.swig(),
            AlertType.TORRENT_FINISHED.swig(),
            AlertType.SAVE_RESUME_DATA.swig(),
            AlertType.SAVE_RESUME_DATA_FAILED.swig()
        )

        override fun alert(alert: Alert<*>) {
            when (alert.type()) {
                AlertType.ADD_TORRENT -> {
                    // Libtorrent invokes listeners on its alert thread. Keep all
                    // native handle/session mutations on the serialized command
                    // executor so ADD alerts cannot race Pause, Remove or shutdown.
                    val handle = runCatching { (alert as AddTorrentAlert).handle() }
                        .getOrElse {
                            android.util.Log.e("MobsterTorrent", "Unable to read added torrent handle.", it)
                            return
                        }
                    commands.execute { processAddedTorrentHandle(handle, metadataReceived = false) }
                }
                AlertType.METADATA_RECEIVED -> {
                    val handle = runCatching { (alert as MetadataReceivedAlert).handle() }
                        .getOrElse {
                            android.util.Log.e("MobsterTorrent", "Unable to read torrent metadata handle.", it)
                            return
                        }
                    commands.execute { processAddedTorrentHandle(handle, metadataReceived = true) }
                }
                AlertType.TORRENT_FINISHED -> commands.execute { refreshSnapshots() }
                AlertType.SAVE_RESUME_DATA -> {
                    try {
                        val resumeAlert = alert as SaveResumeDataAlert
                        // Resume params carry the full v1/v2 identity. Avoid the
                        // legacy SHA-1-only handle accessor for pure-v2 torrents.
                        val params = resumeAlert.params()
                        val id = params.getInfoHashes().getBest().toHex().lowercase()
                        val bytes = AddTorrentParams.writeResumeDataBuf(params)
                        synchronized(resumeDataLock) {
                            // Re-check under the same lock used by removal. If
                            // removal won the race, this late alert is discarded.
                            if (magnets.containsKey(id)) {
                                if (bytes.isEmpty()) {
                                    android.util.Log.e("MobsterTorrent", "Libtorrent returned empty resume data for $id.")
                                } else if (!writeAtomically(resumeFile(id), bytes)) {
                                    android.util.Log.e("MobsterTorrent", "Could not persist resume data for $id; next startup must recheck payload files.")
                                }
                            }
                        }
                    } catch (error: Throwable) {
                        android.util.Log.e("MobsterTorrent", "Unable to process torrent resume-data alert.", error)
                    } finally {
                        shutdownResumeLatch?.countDown()
                    }
                }
                AlertType.SAVE_RESUME_DATA_FAILED -> {
                    runCatching {
                        val failed = alert as SaveResumeDataFailedAlert
                        val id = failed.handle().infoHash().toHex().lowercase()
                        android.util.Log.w("MobsterTorrent", "Resume data save failed for $id: ${failed.error()}")
                    }
                    shutdownResumeLatch?.countDown()
                }
                else -> Unit
            }
        }
    }

    /**
     * Register an added torrent only after its identity can be matched to the
     * durable task registry. V2-only magnets do not have a SHA-1 identity while
     * metadata is still being fetched; keep their handle pending until the
     * METADATA_RECEIVED alert supplies the full SHA-256 identity.
     */
    private fun processAddedTorrentHandle(handle: TorrentHandle, metadataReceived: Boolean) {
        runCatching {
            if (!handle.isValid()) return
            val id = torrentIdentity(handle)
            if (!magnets.containsKey(id)) {
                val hasMetadata = metadataReceived || runCatching { handle.torrentFile() != null }.getOrDefault(false)
                if (!hasMetadata) {
                    android.util.Log.d("MobsterTorrent", "Waiting for metadata before resolving torrent identity.")
                    return
                }
                // A user may remove a magnet while metadata is being fetched.
                // A metadata-backed identity mismatch is safe to discard.
                runCatching { session?.remove(handle) }
                return
            }
            handles[id] = handle
            runCatching { handle.unsetFlags(TorrentFlags.AUTO_MANAGED) }
            if (pausedIds.contains(id)) runCatching { handle.pause() }
            else runCatching { handle.resume() }
            refreshSnapshots()
        }.onFailure {
            android.util.Log.e("MobsterTorrent", "Unable to apply added torrent state.", it)
        }
    }

    /** Start the correct Android transfer lifecycle from a visible user action. */
    fun ensureService(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
            MobsterTorrentTransferJobService.schedule(context)
        ) return
        val intent = Intent(context, MobsterTorrentService::class.java)
        ContextCompat.startForegroundService(context, intent)
    }

    /**
     * On Android 14+, an existing UIDT job restores itself after process death.
     * If no job is active, leave saved transfers visible and let the user tap
     * Resume; scheduling a new UIDT job must be tied to that visible action.
     */
    fun restoreServiceIfNeeded(context: Context) {
        val saved = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getStringSet(KEY_TASKS, emptySet()).orEmpty().isNotEmpty()
        mutableHasSavedTasks.value = saved
        if (saved && Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) ensureService(context)
    }

    /** Called by MobsterTorrentService after it has entered the foreground. */
    fun startEngine(context: Context) {
        appContext = context.applicationContext
        commands.execute { ensureStarted(context.applicationContext) }
    }

    fun addMagnet(context: Context, magnetUri: String, sequentialDownload: Boolean = false): String {
        val id = infoHashFromMagnet(magnetUri)
            ?: throw IllegalArgumentException("Magnet link must contain a valid BitTorrent info hash")
        ensureService(context)
        startEngine(context)
        commands.execute {
            val app = context.applicationContext
            ensureStarted(app)
            if (magnets.containsKey(id)) return@execute
            val saveDir = torrentDirectory(app)
            val flags = if (sequentialDownload) TorrentFlags.SEQUENTIAL_DOWNLOAD else torrent_flags_t()
            // Publish the task identity before async_add_torrent can emit its
            // ADD_TORRENT alert on libtorrent's alert thread.
            magnets[id] = magnetUri
            if (sequentialDownload) sequentialIds.add(id) else sequentialIds.remove(id)
            if (!persistTasks(app)) {
                magnets.remove(id)
                sequentialIds.remove(id)
                android.util.Log.e("MobsterTorrent", "Rejected magnet $id because its recovery record could not be saved.")
                return@execute
            }
            runCatching { session?.download(magnetUri, saveDir, flags) }
                .onFailure { error ->
                    magnets.remove(id)
                    sequentialIds.remove(id)
                    persistTasks(app)
                    android.util.Log.e("MobsterTorrent", "Unable to add magnet $id", error)
                }
            refreshSnapshots()
        }
        return id
    }

    /**
     * Import a .torrent descriptor through Android's document picker.
     * The descriptor is copied into app-private storage so process-death
     * recovery never depends on a temporary content:// grant.
     */
    fun addTorrentFile(context: Context, uri: Uri, sequentialDownload: Boolean = false): String {
        val bytes = context.contentResolver.openInputStream(uri)?.use { input ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(64 * 1024)
            var total = 0
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                total += count
                if (total > 10 * 1024 * 1024) {
                    throw IllegalArgumentException("Torrent descriptor is larger than 10 MB.")
                }
                output.write(buffer, 0, count)
            }
            output.toByteArray()
        } ?: throw IllegalArgumentException("Could not open the selected .torrent file.")
        val parsed = runCatching { TorrentInfo(bytes) }
            .getOrElse { throw IllegalArgumentException("The selected file is not a valid .torrent descriptor.", it) }
        if (!parsed.isValid || parsed.numFiles() <= 0) {
            throw IllegalArgumentException("The selected .torrent descriptor contains no downloadable files.")
        }
        val id = parsed.infoHashes().getBest().toHex().lowercase()
        if (id.isBlank() || id.all { it == '0' }) {
            throw IllegalArgumentException("The .torrent descriptor has no usable info hash.")
        }
        val app = context.applicationContext
        val descriptor = File(torrentDirectory(app), "$id.torrent")
        if (!writeAtomically(descriptor, bytes)) {
            throw IllegalStateException("Could not safely store the selected .torrent descriptor.")
        }
        ensureService(app)
        startEngine(app)
        commands.execute {
            ensureStarted(app)
            if (magnets.containsKey(id)) return@execute
            val flags = if (sequentialDownload) TorrentFlags.SEQUENTIAL_DOWNLOAD else torrent_flags_t()
            magnets[id] = TORRENT_FILE_PREFIX + descriptor.absolutePath
            if (sequentialDownload) sequentialIds.add(id) else sequentialIds.remove(id)
            if (!persistTasks(app)) {
                magnets.remove(id)
                sequentialIds.remove(id)
                descriptor.delete()
                android.util.Log.e("MobsterTorrent", "Rejected torrent file $id because its recovery record could not be saved.")
                return@execute
            }
            runCatching {
                session?.download(TorrentInfo(descriptor), torrentDirectory(app), null, null, null, flags)
            }.onFailure { error ->
                magnets.remove(id)
                sequentialIds.remove(id)
                descriptor.delete()
                persistTasks(app)
                android.util.Log.e("MobsterTorrent", "Unable to add torrent file $id", error)
            }
            refreshSnapshots()
        }
        return id
    }

    fun pause(id: String) {
        commands.execute {
            if (!magnets.containsKey(id)) return@execute
            val wasPaused = pausedIds.contains(id)
            pausedIds.add(id)
            val app = appContext
            if (app == null || !persistTasks(app)) {
                if (!wasPaused) pausedIds.remove(id)
                refreshSnapshots()
                android.util.Log.e("MobsterTorrent", "Could not pause $id because its paused state could not be persisted.")
                return@execute
            }
            handles[id]?.takeIf { it.isValid() }?.let {
                runCatching { it.pause() }
                runCatching { it.saveResumeData() }
            }
            refreshSnapshots()
        }
    }

    fun resume(context: Context, id: String) {
        // This call is always made from the visible Downloads UI, so scheduling
        // a new UIDT job is tied to an explicit user action.
        ensureService(context)
        startEngine(context)
        commands.execute {
            val app = context.applicationContext
            ensureStarted(app)
            if (!magnets.containsKey(id)) return@execute
            val wasPaused = pausedIds.remove(id)
            if (!persistTasks(app)) {
                if (wasPaused) pausedIds.add(id)
                refreshSnapshots()
                android.util.Log.e("MobsterTorrent", "Could not resume $id because its runnable state could not be persisted.")
                return@execute
            }
            handles[id]?.takeIf { it.isValid() }?.let { runCatching { it.resume() } }
            refreshSnapshots()
        }
    }

    fun resumeAll(context: Context) {
        ensureService(context)
        startEngine(context)
        commands.execute {
            val app = context.applicationContext
            ensureStarted(app)
            val previousPaused = pausedIds.toSet()
            pausedIds.clear()
            if (!persistTasks(app)) {
                pausedIds.addAll(previousPaused)
                refreshSnapshots()
                android.util.Log.e("MobsterTorrent", "Could not resume all torrents because the task registry update failed.")
                return@execute
            }
            handles.values.forEach { handle ->
                if (handle.isValid()) runCatching { handle.resume() }
            }
            refreshSnapshots()
        }
    }

    /** Gracefully pause every transfer before dismissing its background lifecycle. */
    fun pauseAll(context: Context) {
        val app = context.applicationContext
        appContext = app
        commands.execute {
            ensureStarted(app)
            val previousPaused = pausedIds.toSet()
            pausedIds.addAll(magnets.keys)
            if (!persistTasks(app)) {
                pausedIds.clear()
                pausedIds.addAll(previousPaused)
                refreshSnapshots()
                android.util.Log.e("MobsterTorrent", "Could not pause all torrents because the task registry update failed.")
                return@execute
            }
            magnets.keys.toList().forEach { id ->
                handles[id]?.takeIf { it.isValid() }?.let { handle ->
                    runCatching { handle.pause() }
                    runCatching { handle.saveResumeData() }
                }
            }
            refreshSnapshots()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                MobsterTorrentTransferJobService.cancel(app)
            } else {
                app.stopService(Intent(app, MobsterTorrentService::class.java))
            }
        }
    }

    /**
     * null means the native session/task list is still being restored.
     * A Boolean is returned only after the engine has finished loading saved tasks.
     */
    fun hasRunnableTransfers(): Boolean? =
        if (!engineReady) null else magnets.keys.any { id -> !pausedIds.contains(id) }

    /**
     * Read the durable task registry for JobService.onStopJob(). The in-memory
     * maps may be empty while the engine is shutting down or before restoration
     * completes, so reschedule decisions must use persisted task identities.
     */
    fun hasPersistedRunnableTransfers(context: Context): Boolean {
        val preferences = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val tasks = preferences.getStringSet(KEY_TASKS, emptySet()).orEmpty()
        val paused = preferences.getStringSet(KEY_PAUSED, emptySet()).orEmpty()
        return tasks.any { encoded ->
            val separator = encoded.indexOf('\t')
            separator > 0 && encoded.substring(0, separator) !in paused
        }
    }

    /** Removes the task but intentionally leaves completed and partial payload files. */
    fun remove(id: String) {
        commands.execute {
            val source = magnets.remove(id) ?: return@execute
            val wasPaused = pausedIds.remove(id)
            val wasSequential = sequentialIds.remove(id)

            // Commit the recovery-registry removal before touching native state
            // or deleting descriptor/resume files. If storage is unavailable,
            // restore the in-memory record and leave the transfer recoverable.
            val app = appContext
            if (app == null || !persistTasks(app)) {
                magnets[id] = source
                if (wasPaused) pausedIds.add(id)
                if (wasSequential) sequentialIds.add(id)
                refreshSnapshots()
                android.util.Log.e("MobsterTorrent", "Could not remove torrent $id because its registry update failed.")
                return@execute
            }

            val handle = handles.remove(id)
            if (handle != null && handle.isValid()) {
                runCatching { session?.remove(handle) }
                    .onFailure { android.util.Log.w("MobsterTorrent", "Native removal failed for $id", it) }
            }
            if (source.startsWith(TORRENT_FILE_PREFIX)) {
                ownedTorrentDescriptor(
                    app,
                    id,
                    source.removePrefix(TORRENT_FILE_PREFIX)
                )?.delete()
            }
            synchronized(resumeDataLock) {
                // A SAVE_RESUME_DATA alert may have been queued just before
                // the task was removed. Keep its final write ordered before
                // cleanup so deleted tasks cannot leave orphaned checkpoints.
                File(torrentDirectory(app), "$id$RESUME_SUFFIX").delete()
            }
            refreshSnapshots()

            if (magnets.isEmpty()) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    MobsterTorrentTransferJobService.cancel(app)
                } else {
                    app.stopService(Intent(app, MobsterTorrentService::class.java))
                }
            }
        }
    }

    private fun ensureStarted(context: Context) {
        if (session?.isRunning == true) {
            engineReady = true
            return
        }
        engineReady = false
        appContext = context.applicationContext
        val saveDir = torrentDirectory(context)
        val stateFile = File(saveDir, "session.state")
        val restoredParams = if (stateFile.isFile) {
            runCatching { SessionParams(stateFile) }.getOrNull()
        } else null

        val manager = SessionManager()
        manager.addListener(alerts)
        val sessionParams = restoredParams ?: SessionParams()
        // Keep peer discovery useful without allowing a swarm to consume
        // unbounded sockets and memory on a mobile device.
        val settings = sessionParams.settings
        settings.connectionsLimit(120)
        settings.maxPeerlistSize(2_500)
        sessionParams.settings = settings
        manager.start(sessionParams)
        session = manager
        sessionPausedForNetworkPolicy = false

        val preferences = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        pausedIds.clear()
        pausedIds.addAll(preferences.getStringSet(KEY_PAUSED, emptySet()).orEmpty())
        sequentialIds.clear()
        sequentialIds.addAll(preferences.getStringSet(KEY_SEQUENTIAL, emptySet()).orEmpty())
        val stored = preferences.getStringSet(KEY_TASKS, emptySet()).orEmpty().toList()
        mutableHasSavedTasks.value = stored.isNotEmpty()
        // Rebuild the in-memory registry from durable preferences on every
        // session start; stopEngine deliberately keeps UI pause state alive.
        magnets.clear()
        val invalidSavedTasks = mutableSetOf<String>()
        stored.forEach { encoded ->
            val separator = encoded.indexOf('\t')
            if (separator <= 0 || separator >= encoded.lastIndex) {
                android.util.Log.w("MobsterTorrent", "Ignoring malformed saved torrent task")
                return@forEach
            }
            val id = encoded.substring(0, separator)
            val source = encoded.substring(separator + 1)
            if (!id.matches(Regex("(?:[0-9a-f]{40}|[0-9a-f]{64})"))) {
                android.util.Log.w("MobsterTorrent", "Ignoring saved torrent with invalid identity")
                return@forEach
            }
            magnets[id] = source
            val restored = restoreTorrent(manager, id, saveDir)
            if (!restored) {
                val flags = if (sequentialIds.contains(id)) TorrentFlags.SEQUENTIAL_DOWNLOAD else torrent_flags_t()
                val readded = runCatching {
                    if (source.startsWith(TORRENT_FILE_PREFIX)) {
                        val descriptor = ownedTorrentDescriptor(
                            context,
                            id,
                            source.removePrefix(TORRENT_FILE_PREFIX)
                        ) ?: throw IllegalStateException("Saved .torrent descriptor is missing or outside app storage.")
                        manager.download(TorrentInfo(descriptor), saveDir, null, null, null, flags)
                    } else {
                        if (!source.startsWith("magnet:", ignoreCase = true)) {
                            throw IllegalStateException("Saved magnet source is invalid.")
                        }
                        manager.download(source, saveDir, flags)
                    }
                    true
                }.onFailure { android.util.Log.e("MobsterTorrent", "Unable to restore $id", it) }.getOrDefault(false)
                if (!readded) {
                    magnets.remove(id)
                    pausedIds.remove(id)
                    sequentialIds.remove(id)
                    resumeFile(id).delete()
                    invalidSavedTasks.add(id)
                }
            }
        }
        if (invalidSavedTasks.isNotEmpty() || stored.size != magnets.size) {
            persistTasks(context)
        }

        applyNetworkPolicy()
        lastResumeCheckpointAt = System.currentTimeMillis()
        if (tickerTask?.isCancelled != false) {
            tickerTask = ticker.scheduleAtFixedRate({
                applyNetworkPolicy()
                refreshSnapshots()
                val now = System.currentTimeMillis()
                if (now - lastResumeCheckpointAt >= RESUME_INTERVAL_SECONDS * 1000L) {
                    persistSessionState()
                    requestPeriodicResumeData()
                    lastResumeCheckpointAt = now
                }
            }, 2, NETWORK_POLICY_POLL_SECONDS, TimeUnit.SECONDS)
        }
        refreshSnapshots()
        engineReady = true
    }

    /**
     * Restore verified piece state from libtorrent fast-resume data. If the
     * resume file is absent/corrupt, the magnet is re-added and libtorrent
     * rechecks the existing payload files instead of trusting stale data.
     */
    private fun restoreTorrent(manager: SessionManager, id: String, saveDir: File): Boolean {
        val file = resumeFile(id)
        if (!file.isFile || file.length() == 0L) return false
        return runCatching {
            val ec = error_code()
            val nativeParams = libtorrent.read_resume_data_ex(
                Vectors.bytes2byte_vector(file.readBytes()),
                ec
            )
            if (ec.value() != 0) throw IllegalStateException("Invalid resume data: ${ec.message()}")
            val params = AddTorrentParams(nativeParams)
            // Resume files are local recovery inputs, not trusted task identity.
            // A stale/misplaced file must never attach a different swarm under
            // this task's registry key or receive its pause/sequential policy.
            val restoredId = params.getInfoHashes().getBest().toHex().lowercase()
            if (restoredId != id) {
                throw IllegalStateException("Resume data info hash does not match task $id.")
            }
            params.setSavePath(saveDir.absolutePath)
            if (sequentialIds.contains(id)) {
                params.setFlags(params.getFlags().or_(TorrentFlags.SEQUENTIAL_DOWNLOAD))
            }
            SessionHandle(manager.swig()).asyncAddTorrent(params)
            true
        }.onFailure {
            android.util.Log.w("MobsterTorrent", "Discarding invalid resume data for $id", it)
            file.delete()
        }.getOrDefault(false)
    }

    private fun requestPeriodicResumeData() {
        handles.values.forEach { handle ->
            if (handle.isValid()) runCatching { handle.saveResumeData() }
        }
    }

    /** Apply the same Wi-Fi-only preference used by WorkManager downloads. */
    private fun applyNetworkPolicy() {
        val context = appContext ?: return
        val manager = session ?: return
        val wifiOnly = context.getSharedPreferences("vidzap_settings", Context.MODE_PRIVATE)
            .getBoolean("downloads_wifi_only", false)
        val meteredOrOffline = wifiOnly && !MobsterNetworkPolicy.hasValidatedWifi(context)

        if (meteredOrOffline && !sessionPausedForNetworkPolicy) {
            runCatching { manager.pause() }
            sessionPausedForNetworkPolicy = true
        } else if (!meteredOrOffline && sessionPausedForNetworkPolicy) {
            runCatching { manager.resume() }
            sessionPausedForNetworkPolicy = false
        }
    }

    /**
     * Ask every torrent for fast-resume data and wait briefly for its async
     * save alert before destroying the native session. This is separate from
     * saveSessionState(), which only stores session/DHT settings.
     */
    private fun saveAllResumeDataBeforeShutdown() {
        val active = handles.values.filter { it.isValid() }
        if (active.isEmpty()) return
        val latch = CountDownLatch(active.size)
        shutdownResumeLatch = latch
        active.forEach { handle ->
            runCatching { handle.saveResumeData() }.onFailure { latch.countDown() }
        }
        runCatching { latch.await(SHUTDOWN_RESUME_TIMEOUT_SECONDS, TimeUnit.SECONDS) }
        shutdownResumeLatch = null
    }

    /** Persist libtorrent session/DHT state atomically. */
    private fun persistSessionState() {
        val manager = session ?: return
        val bytes = runCatching { manager.saveState() }.getOrNull() ?: return
        if (bytes.isEmpty()) return
        writeAtomically(File(torrentDirectory(appContext ?: return), "session.state"), bytes)
    }

    private fun writeAtomically(target: File, bytes: ByteArray): Boolean {
        val temporary = File(target.parentFile, target.name + ".tmp")
        return runCatching {
            check(target.parentFile?.isDirectory == true || target.parentFile?.mkdirs() == true) {
                "Could not create the torrent storage directory."
            }
            FileOutputStream(temporary).use { stream ->
                stream.write(bytes)
                stream.fd.sync()
            }
            // Same-directory rename replaces the old checkpoint atomically.
            // Deleting the destination first creates a crash window with no
            // valid resume file if the process dies before the rename.
            android.system.Os.rename(temporary.absolutePath, target.absolutePath)
            true
        }.onFailure {
            runCatching { temporary.delete() }
            android.util.Log.e("MobsterTorrent", "Unable to persist ${target.name}", it)
        }.getOrDefault(false)
    }

    fun stopEngine(onStopped: (() -> Unit)? = null) {
        commands.execute {
            try {
                val manager = session
                if (manager != null && manager.isRunning) {
                    saveAllResumeDataBeforeShutdown()
                    persistSessionState()
                    runCatching { manager.stop() }
                }
                session = null
                engineReady = false
                handles.clear()
                // Keep pausedIds in memory and on disk; clearing them here caused
                // the UI to lose paused state until the next process restart.
                tickerTask?.cancel(false)
                tickerTask = null
                refreshSnapshots()
            } finally {
                onStopped?.invoke()
            }
        }
    }

    private fun torrentDirectory(context: Context): File =
        File(context.filesDir, "torrents").apply { mkdirs() }

    /**
     * Persisted .torrent paths are recovery metadata, not trusted filesystem
     * authority. Only read/delete the exact descriptor owned by this task in
     * the app-private torrent directory.
     */
    private fun ownedTorrentDescriptor(context: Context, id: String, path: String): File? =
        runCatching {
            if (!id.matches(Regex("(?:[0-9a-f]{40}|[0-9a-f]{64})"))) return@runCatching null
            val root = torrentDirectory(context).canonicalFile
            val candidate = File(path).canonicalFile
            if (candidate.parentFile != root ||
                candidate.name != "$id.torrent" ||
                !candidate.isFile
            ) return@runCatching null
            candidate
        }.getOrNull()

    private fun resumeFile(id: String): File {
        val context = appContext ?: throw IllegalStateException("Torrent engine context is not initialized")
        return File(torrentDirectory(context), "$id$RESUME_SUFFIX")
    }

    private fun persistTasks(context: Context): Boolean {
        val values = magnets.entries.map { (id, magnet) -> "$id\t$magnet" }.toSet()
        // Torrent task identities are the recovery index for magnet and
        // descriptor sources. Flush them before the command executor proceeds
        // to add/remove native transfers so a process death cannot silently
        // forget a newly accepted task.
        val persisted = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putStringSet(KEY_TASKS, values)
            .putStringSet(KEY_PAUSED, pausedIds.toSet())
            .putStringSet(KEY_SEQUENTIAL, sequentialIds.toSet())
            .commit()
        if (!persisted) {
            android.util.Log.e("MobsterTorrent", "Could not durably persist the torrent task registry.")
            return false
        }
        mutableHasSavedTasks.value = values.isNotEmpty()
        return true
    }

    /**
     * Prefer the full v1/v2 identity exposed by TorrentInfo. The legacy
     * TorrentHandle.infoHash() accessor is SHA-1-only and truncates/loses
     * identity for v2-only torrents.
     */
    private fun torrentIdentity(handle: TorrentHandle): String {
        val metadataIdentity = runCatching {
            handle.torrentFile()?.infoHashes()?.getBest()?.toHex()?.lowercase()
        }.getOrNull()
        return metadataIdentity?.takeIf { it.isNotBlank() }
            ?: handle.infoHash().toHex().lowercase()
    }

    private fun refreshSnapshots() {
        val current = handles.entries.mapNotNull { (id, handle) ->
            runCatching {
                if (!handle.isValid()) return@mapNotNull null
                val status = handle.status()
                MobsterTorrentSnapshot(
                    id = id,
                    name = status.name().ifBlank { "Torrent $id" },
                    progress = status.progress().coerceIn(0f, 1f),
                    downloadedBytes = status.totalDone(),
                    totalBytes = status.totalWanted(),
                    downloadBytesPerSecond = status.downloadRate(),
                    uploadBytesPerSecond = status.uploadRate(),
                    connectedPeers = status.numPeers(),
                    connectedSeeds = status.numSeeds(),
                    paused = pausedIds.contains(id),
                    seeding = status.isSeeding(),
                    savePath = handle.savePath()
                )
            }.getOrNull()
        }.sortedBy { it.name.lowercase() }
        mutableDownloads.value = current
    }

    private fun infoHashFromMagnet(value: String): String? {
        val uri = runCatching { Uri.parse(value) }.getOrNull() ?: return null
        if (!uri.scheme.equals("magnet", ignoreCase = true)) return null

        var v2Fallback: String? = null
        val exactTopics = runCatching { uri.getQueryParameters("xt") }.getOrDefault(emptyList())
        for (topic in exactTopics) {
            val type = topic.substringBeforeLast(':', "").substringAfterLast(':')
            val raw = topic.substringAfterLast(':').trim()

            if (type.equals("urn:btih", ignoreCase = true) ||
                topic.startsWith("urn:btih:", ignoreCase = true)
            ) {
                if (raw.matches(Regex("[0-9a-fA-F]{40}"))) return raw.lowercase()
                val decoded = decodeBase32(raw) ?: continue
                if (raw.length == 32 && decoded.size == 20) {
                    return decoded.toHexString()
                }
            }

            if (type.equals("urn:btmh", ignoreCase = true) ||
                topic.startsWith("urn:btmh:", ignoreCase = true)
            ) {
                // BEP 52 SHA-256 multihash: 0x12 (sha2-256), 0x20 (32-byte digest).
                if (raw.matches(Regex("1220[0-9a-fA-F]{64}"))) {
                    v2Fallback = raw.substring(4).lowercase()
                    continue
                }
                // Some magnet producers encode the 34-byte multihash as base32.
                val decoded = decodeBase32(raw) ?: continue
                if (decoded.size == 34 &&
                    (decoded[0].toInt() and 0xff) == 0x12 &&
                    (decoded[1].toInt() and 0xff) == 0x20
                ) {
                    v2Fallback = decoded.copyOfRange(2, 34).toHexString()
                }
            }
        }
        return v2Fallback
    }

    private fun decodeBase32(encoded: String): ByteArray? {
        if (encoded.isBlank() || !encoded.matches(Regex("[A-Za-z2-7]+"))) return null
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"
        var buffer = 0
        var bits = 0
        val bytes = ArrayList<Byte>(encoded.length * 5 / 8)
        for (char in encoded.uppercase()) {
            val value5 = alphabet.indexOf(char)
            if (value5 < 0) return null
            buffer = (buffer shl 5) or value5
            bits += 5
            while (bits >= 8) {
                bits -= 8
                bytes.add(((buffer shr bits) and 0xff).toByte())
            }
        }
        return bytes.toByteArray()
    }

    private fun ByteArray.toHexString(): String =
        joinToString("") { "%02x".format(it.toInt() and 0xff) }
}
