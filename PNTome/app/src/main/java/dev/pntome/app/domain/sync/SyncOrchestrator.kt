package dev.pntome.app.domain.sync

import dev.pntome.app.data.folders.FolderRepository
import dev.pntome.app.data.pairing.PairingStore
import dev.pntome.app.data.sync.SyncSummaryStore
import dev.pntome.app.domain.folders.LibraryRefresher
import dev.pntome.app.domain.model.PairingRecord
import dev.pntome.app.net.server.LanKind
import dev.pntome.app.domain.model.SyncState
import dev.pntome.app.domain.model.SyncSummary
import dev.pntome.app.domain.model.Track
import dev.pntome.app.log.PNTomeLog
import dev.pntome.app.log.Logger
import dev.pntome.app.net.garmin.ControlChannel
import dev.pntome.app.net.garmin.messages.SyncManifest
import dev.pntome.app.net.garmin.messages.SyncStatus
import dev.pntome.app.net.server.PNTomeHttpServer
import dev.pntome.app.net.server.ServerTransferMonitor
import dev.pntome.app.net.server.SyncSession
import dev.pntome.app.net.server.SyncSessionHolder
import dev.pntome.app.net.server.WifiGuard
import dev.pntome.app.net.server.WifiStatus
import dev.pntome.app.net.garmin.ConnectionState
import dev.pntome.app.net.garmin.messages.ControlMessage
import dev.pntome.app.net.garmin.messages.Ping
import dev.pntome.app.net.garmin.messages.Stats
import dev.pntome.app.net.garmin.messages.WatchLogLine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.filter
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import dev.pntome.app.net.server.TransferProgress
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.sync.Mutex
import javax.inject.Inject
import javax.inject.Singleton

/** Minimum gap between projected server-progress updates (logs/notification), unless a track finished. */
private const val SERVER_PROGRESS_INTERVAL_MS = 1000L

/** How long to wait for the watch's final `SYNC_STATUS` after the server has sent every file. */
internal const val FINAL_STATUS_TIMEOUT_MS = 120_000L

/** Give up when neither the watch nor the server has shown any activity for this long. */
internal const val IDLE_TIMEOUT_MS = 300_000L

/** How often the timeouts are checked. */
internal const val TIMEOUT_TICK_MS = 2_000L

/** Clean-up after cancel: max wait for the cancelled sync coroutine to finish its teardown. */
internal const val CLEANUP_JOIN_TIMEOUT_MS = 5_000L

/** Clean-up after cancel: max time for re-connecting the control channel. */
internal const val CLEANUP_CONNECT_TIMEOUT_MS = 10_000L

/** Clean-up after cancel: how long to wait for STATS after each PING. */
internal const val CLEANUP_STATS_TIMEOUT_MS = 8_000L

/** Clean-up after cancel: PINGs sent before giving up on STATS. */
internal const val CLEANUP_PING_ATTEMPTS = 2

/** Clean-up after cancel: after STATS, keep listening for watch log lines until this quiet gap. */
internal const val CLEANUP_LOG_QUIET_MS = 2_500L

/** Clean-up after cancel: hard cap on listening for watch log lines after STATS. */
internal const val CLEANUP_LOG_WINDOW_MS = 10_000L

/**
 * Orchestration core of a sync (design §5.6; Req 5.6, 5.7, 6.1–6.6, 8.3).
 *
 * Wires together the pieces built in earlier tasks into a single, drivable sync flow:
 * 1. build the wire [dev.pntome.app.net.garmin.messages.Manifest] from the Room track cache
 *    (pure [ManifestBuilder]),
 * 2. start the local [PNTomeHttpServer] bound to the Wi-Fi LAN,
 * 3. install a [SyncSession] (manifest + per-track SAF `documentUri` + `secret`) in the
 *    [SyncSessionHolder] so `/manifest` and `/media/{trackId}` serve this sync,
 * 4. send `SYNC_MANIFEST { serverUrl, tracks }` to the watch over the [ControlChannel],
 * 5. collect `SYNC_STATUS` replies and project them onto [state] as [SyncState.Running],
 * 6. on a terminal status write a [SyncSummary] and transition to [SyncState.Completed],
 * 7. always stop the server and clear the session on completion/cancel/error (Req 5.6).
 *
 * ## State
 * The current sync state is exposed as a hot [state] `StateFlow<SyncState>` the `SyncViewModel`
 * (task 10) collects. It starts [SyncState.Idle] and moves through
 * `Preparing → Running(…) → Completed/Error/Cancelled` and back toward a resting state.
 *
 * ## Single-sync mutex (Req 6.6)
 * [startSync] refuses to begin a second sync while one is active. A non-suspending guard
 * ([Mutex.tryLock]) is used so a concurrent trigger is *rejected* (returns without disturbing
 * the in-flight sync) rather than queued — concurrent syncs are a user error, not work to defer.
 *
 * ## Manifest / secret decision
 * The [SyncManifest] wire type carries `pairingId`, `serverUrl`, and `tracks` only — it has **no
 * `secret` field** (see `ControlMessage.kt`). The shared secret is established at pairing and
 * authenticates HTTP requests; it travels on the [SyncSession] (`SyncSession.secret`, consumed by
 * `DefaultSecretProvider` for the `X-PNTome-Secret` gate), **not** on the control message. This
 * matches the actual message type where it diverges from design §5.6's `SYNC_MANIFEST { …, secret }`
 * sketch.
 *
 * ## Cancel semantics
 * There is no `CANCEL` message in the control protocol. [cancelSync] therefore stops the local
 * server and clears the session (the watch observes the data channel going away and stops
 * fetching), cancels the running [startSync] coroutine, and then runs a clean-up phase
 * ([SyncState.CleaningUp]): it re-connects the control channel (re-registering for watch
 * messages, in case the phone stopped receiving them) and sends `PING` until the watch answers
 * with `STATS`, which carries the watch's report of what it really stored. Debug watch builds
 * also forward their log on that `PING`, so clean-up listens a little longer for those lines.
 * It ends in [SyncState.Cancelled]. No new wire type is invented.
 *
 * ## Scope / testability
 * Collaborators are injected; [ControlChannel] is already an interface (fakeable). The server
 * and stores are concrete `@Singleton`s today — task 9.4 can wrap/relocate them behind
 * interfaces if needed, but the orchestration logic here depends only on their small public
 * surface. The incoming-status collection runs on the caller's coroutine inside [startSync] so
 * no long-lived background scope is owned here; the foreground service (task 9.2) provides the
 * scope that keeps a sync alive when backgrounded.
 */
@Singleton
class SyncOrchestrator @Inject constructor(
    private val folderRepository: FolderRepository,
    private val pairingStore: PairingStore,
    private val summaryStore: SyncSummaryStore,
    private val controlChannel: ControlChannel,
    private val httpServer: PNTomeHttpServer,
    private val sessionHolder: SyncSessionHolder,
    private val transferMonitor: ServerTransferMonitor,
    private val wifiGuard: WifiGuard,
    private val libraryRefresher: LibraryRefresher,
    private val logger: Logger = PNTomeLog,
    private val bookmarkPusher: dev.pntome.app.domain.bookmarks.BookmarkPusher? = null,
) {

    private val _state = MutableStateFlow<SyncState>(SyncState.Idle)

    /** Logcat tag for sync-orchestration diagnostics (filter: `adb logcat -s PNTome.Sync`). */
    private val tag = "PNTome.Sync"

    /** Live sync state for the UI (task 10) to collect. Starts [SyncState.Idle]. */
    val state: StateFlow<SyncState> = _state.asStateFlow()

    /**
     * Guards against a second concurrent sync (Req 6.6). Held for the whole [startSync] body and
     * released in its `finally`; a concurrent caller fails [Mutex.tryLock] and returns.
     */
    private val syncMutex = Mutex()

    /** See [FINAL_STATUS_TIMEOUT_MS]; a var so unit tests can shorten it. */
    internal var finalStatusTimeoutMs: Long = FINAL_STATUS_TIMEOUT_MS

    /** See [IDLE_TIMEOUT_MS]; a var so unit tests can shorten it. */
    internal var idleTimeoutMs: Long = IDLE_TIMEOUT_MS

    /** See [TIMEOUT_TICK_MS]; a var so unit tests can shorten it. */
    internal var timeoutTickMs: Long = TIMEOUT_TICK_MS

    /** Clean-up timings (see the CLEANUP_* constants); vars so unit tests can shorten them. */
    internal var cleanupJoinTimeoutMs: Long = CLEANUP_JOIN_TIMEOUT_MS
    internal var cleanupConnectTimeoutMs: Long = CLEANUP_CONNECT_TIMEOUT_MS
    internal var cleanupStatsTimeoutMs: Long = CLEANUP_STATS_TIMEOUT_MS
    internal var cleanupPingAttempts: Int = CLEANUP_PING_ATTEMPTS
    internal var cleanupLogQuietMs: Long = CLEANUP_LOG_QUIET_MS
    internal var cleanupLogWindowMs: Long = CLEANUP_LOG_WINDOW_MS

    /** The coroutine running [startSync], so [cancelSync] can stop it; null when idle. */
    @Volatile
    private var activeSyncJob: Job? = null

    /**
     * True while [cancelSync]'s clean-up runs. While set, the cancelled sync can no longer
     * overwrite [state] (see [publish]) and new syncs are refused.
     */
    private val cleaningUp = AtomicBoolean(false)

    /**
     * Run a sync end-to-end, suspending until it reaches a terminal state
     * ([SyncState.Completed], [SyncState.Error], or [SyncState.Cancelled]). Progress is published
     * on [state] as it proceeds.
     *
     * A second call while a sync is active is refused immediately (Req 6.6) and leaves the
     * in-flight sync untouched.
     *
     * The local server is always stopped and the session always cleared before returning,
     * regardless of outcome (Req 5.6), via a `finally` block.
     *
     * @return the terminal [SyncState] this call resolved to (also observable via [state]).
     */
    /**
     * Synchronously move [state] out of any retained terminal value to [SyncState.Preparing]
     * **before** a sync coroutine is launched.
     *
     * [state] is a hot singleton [StateFlow], so it keeps the last terminal value
     * (Completed/Error/Cancelled) between runs. A fresh collector — notably
     * [dev.pntome.app.service.SyncForegroundService]'s state observer — replays that retained value
     * the instant it subscribes. If that replayed value is terminal, the service calls
     * `stopSelf()` immediately, which cancels the just-launched [startSync] coroutine and surfaces
     * as a spurious `JobCancellationException`. Calling this first makes the replayed value
     * [SyncState.Preparing], so the observer sees a correct in-progress state instead.
     */
    fun beginSync() {
        if (cleaningUp.get()) {
            logger.w(tag, "beginSync ignored: clean-up after cancel is still running")
            return
        }
        _state.value = SyncState.Preparing
    }

    suspend fun startSync(): SyncState {
        // A new sync must not start while the previous one is still being cleaned up.
        if (cleaningUp.get()) {
            logger.w(tag, "startSync rejected: clean-up after cancel is still running")
            return _state.value
        }
        // Req 6.6: reject a concurrent sync without disturbing the active one.
        if (!syncMutex.tryLock()) {
            logger.w(tag, "startSync rejected: a sync is already active (Req 6.6)")
            return _state.value
        }
        activeSyncJob = currentCoroutineContext()[Job]

        try {
            logger.i(tag, "startSync: state=Preparing")
            // Clear any terminal value retained by this singleton StateFlow from a *previous*
            // sync run. Observers that subscribe before this coroutine runs must not see a stale
            // Completed/Error/Cancelled (which would make the foreground service stopSelf() and
            // cancel this very sync). beginSync() already sets Preparing synchronously for that
            // reason; this keeps it true on the direct startSync() path too.
            publish(SyncState.Preparing)

            // Req 6.1: a sync requires an active pairing (pairingId + sharedSecret).
            val pairing = pairingStore.get()
                ?: run {
                    logger.w(tag, "startSync abort: no pairing")
                    return transition(SyncState.Error("Pair with your watch before syncing."))
                }
            logger.i(tag, "startSync: pairing ok (pairingId=${pairing.pairingId})")

            // Re-scan every folder first so the manifest reflects the files on disk NOW. Previously
            // this used whatever was cached when the Folders tab was last opened, so deleted or
            // replaced files could still be sent to the watch. A folder that fails to scan keeps
            // its cached tracks (never treated as empty, which would delete music on the watch).
            val failedScans = libraryRefresher.refreshAll()
            if (failedScans > 0) {
                logger.w(tag, "startSync: $failedScans folder(s) failed to rescan; using their cached tracks")
            }

            // Build the manifest from the (now refreshed) Room track cache (pure mapping).
            val tracks = folderRepository.getAllTracks()
            if (tracks.isEmpty()) {
                logger.w(tag, "startSync abort: no cached tracks (add a folder/scan first)")
                return transition(SyncState.Error("Add a folder with music before syncing."))
            }
            // Audiobook folders (AB-1, AB-3.1): their tracks are flagged `book` and get file-name
            // chapter titles; every folder is naturally ordered with `seq` (AB-2).
            val audiobookFolderIds = folderRepository.getFolders()
                .filter { it.isAudiobook }
                .mapTo(HashSet()) { it.id }
            val manifest = ManifestBuilder.build(tracks, audiobookFolderIds)
            logger.i(
                tag,
                "manifest built: ${manifest.tracks.size} track(s) from ${tracks.size} cached, " +
                    "${audiobookFolderIds.size} audiobook folder(s)"
            )

            // Req 5.7: Wi-Fi precondition — check BEFORE touching the server and refuse to start
            // it when Wi-Fi is down, carrying the centralized "same Wi-Fi network" guidance
            // (WifiGuard.GUIDANCE_MESSAGE). This makes "do not start the server" explicit here
            // rather than relying only on the server's own WifiUnavailable fail-fast (which
            // remains as a backstop below).
            if (wifiGuard.check() is WifiStatus.Unavailable) {
                logger.w(tag, "startSync abort: Wi-Fi unavailable before server start (Req 5.7)")
                return transition(SyncState.Error(WifiGuard.GUIDANCE_MESSAGE))
            }

            // Req 5.1 / 5.8: start the LAN server. Map each outcome to a clear state. The
            // WifiUnavailable branch is a backstop — the guard above normally catches Wi-Fi loss
            // first, but a race (Wi-Fi dropping between the check and the bind) still resolves to
            // the same canonical guidance.
            var networkKind: LanKind? = null
            val serverUrl = when (val result = httpServer.start()) {
                is PNTomeHttpServer.StartResult.Started -> {
                    logger.i(tag, "HTTP server started at ${result.url} (${result.kind.name})")
                    logger.i(tag, "startSync: serving on ${result.kind.name} ${result.host}")
                    networkKind = result.kind
                    result.url
                }
                is PNTomeHttpServer.StartResult.WifiUnavailable -> {
                    logger.w(tag, "HTTP server start: Wi-Fi unavailable (race backstop)")
                    return transition(SyncState.Error(WifiGuard.GUIDANCE_MESSAGE))
                }
                is PNTomeHttpServer.StartResult.Error -> {
                    logger.e(tag, "HTTP server start error: ${result.detail}")
                    return transition(SyncState.Error(result.detail))
                }
            }

            // Install the session the server serves: manifest + per-track SAF documentUri (from
            // the Room cache) + the pairing secret for HTTP auth (Req 8.3). The secret travels
            // here, not on SYNC_MANIFEST (see class doc).
            val documentUriByTrackId: Map<String, String> = tracks.associate { it.id to it.documentUri }
            val session = SyncSession.from(
                manifest = manifest,
                secret = pairing.sharedSecret,
                documentUriFor = { trackId -> documentUriByTrackId[trackId].orEmpty() }
            )
            sessionHolder.set(session)
            // Start watching real HTTP byte activity so the UI shows download progress/speed even
            // if the watch never sends SYNC_STATUS (observed in the field).
            transferMonitor.begin(session)
            // A fresh id per run: the watch echoes it in SYNC_STATUS, so a late status from an
            // older (e.g. cancelled) run cannot end this one.
            val syncId = UUID.randomUUID().toString()
            logger.i(tag, "sync session installed; sending SYNC_MANIFEST (serverUrl=$serverUrl, tracks=${manifest.tracks.size}, syncId=$syncId)")

            // Req 6.1: tell the watch where to fetch and what to fetch. The ControlChannel impl
            // (ConnectIqManager) applies the retry/backoff (Req 10.2).
            //
            // The send runs CONCURRENTLY with progress collection: the Connect IQ SDK sometimes
            // never calls back for a message the watch did receive (observed: no "send ok", yet
            // the watch started downloading), which used to leave the phone on "Preparing" for
            // the whole sync. A send failure still ends the sync, unless the watch has already
            // shown it got the manifest (a status or file bytes).
            val terminal = coroutineScope {
                val manifestSend = async {
                    controlChannel.send(
                        SyncManifest(
                            pairingId = pairing.pairingId,
                            serverUrl = serverUrl,
                            tracks = manifest.tracks,
                            syncId = syncId
                        )
                    )
                }
                try {
                    // Req 6.2 / 6.3: collect SYNC_STATUS updates until a terminal one, projecting
                    // progress onto `state`. collectStatuses returns the terminal SyncState.
                    collectStatuses(
                        pairing,
                        syncId = syncId,
                        totalTracks = manifest.tracks.size,
                        serverUrl = serverUrl,
                        networkKind = networkKind,
                        manifestSend = manifestSend
                    )
                } finally {
                    // A send still waiting for a callback must not keep the sync alive.
                    manifestSend.cancel()
                }
            }
            logger.i(tag, "sync terminal: ${terminal::class.simpleName}")
            val result = transition(terminal)
            // PL-5.2: after a successful sync, push newer phone bookmarks (never throws).
            if (terminal is SyncState.Completed) bookmarkPusher?.pushPending()
            return result
        } catch (c: CancellationException) {
            // Structured-concurrency cancellation (e.g. the foreground service's lifecycleScope
            // being torn down) is NOT a sync failure. Re-throw so cancellation propagates and is
            // not mislabeled as SyncState.Error (this also stops the misleading
            // "sync threw: JobCancellationException" error log). The `finally` below still runs
            // teardown, so the server is stopped and the session cleared regardless.
            logger.i(tag, "sync cancelled; propagating cancellation")
            throw c
        } catch (t: Throwable) {
            logger.e(tag, "sync threw: ${t.javaClass.simpleName}", t)
            return transition(
                SyncState.Error(t.message ?: "Sync failed. Please try again.")
            )
        } finally {
            // Req 5.6: never leave the server running or a session installed.
            logger.i(tag, "sync teardown: stopping server + clearing session")
            // NonCancellable: after a cancel the coroutine is already cancelled, and a suspending
            // stop() would otherwise throw before the server is actually stopped.
            withContext(NonCancellable) { stopServerAndClearSession() }
            activeSyncJob = null
            syncMutex.unlock()
        }
    }

    /**
     * Cancel the active sync (Req 6.5) and clean up. Suspends until clean-up is over.
     *
     * 1. [SyncState.CleaningUp]; stop the local server and clear the session so the watch stops
     *    fetching (there is no `CANCEL` control message, see class doc);
     * 2. cancel the [startSync] coroutine and wait (bounded) for its teardown;
     * 3. recover the control channel and request the watch's `STATS` (see [recoverAndRefresh]);
     * 4. [SyncState.Cancelled].
     *
     * Safe to call when no sync is active (it still stops the server and asks for `STATS`). A call
     * while clean-up is already running is ignored.
     */
    suspend fun cancelSync() {
        if (!cleaningUp.compareAndSet(false, true)) {
            logger.i(tag, "cancelSync ignored: clean-up already running")
            return
        }
        try {
            logger.i(tag, "cancelSync: stopping transfer -> CleaningUp")
            _state.value = SyncState.CleaningUp
            stopServerAndClearSession()
            activeSyncJob?.let { job ->
                job.cancel()
                if (withTimeoutOrNull(cleanupJoinTimeoutMs) { job.join() } == null) {
                    logger.w(tag, "cancelSync: cancelled sync did not finish within ${cleanupJoinTimeoutMs}ms")
                }
            }
            recoverAndRefresh()
        } catch (c: CancellationException) {
            logger.i(tag, "cancelSync: clean-up interrupted")
            throw c
        } catch (t: Throwable) {
            logger.w(tag, "cancelSync: clean-up failed: ${t.javaClass.simpleName}")
        } finally {
            cleaningUp.set(false)
            _state.value = SyncState.Cancelled
            logger.i(tag, "cancelSync: clean-up finished -> Cancelled")
        }
    }

    /**
     * Clean-up step: make sure the phone can hear the watch again and ask it for `STATS`.
     *
     * Re-connecting re-resolves the device and re-registers for app events: a sync can end with
     * the watch's final status and `STATS` never reaching the phone, and a plain `PING` then
     * leaves the old numbers on screen. `STATS` itself is applied by its normal collector (the
     * Sync screen's view model); this only requests it and waits for it, then listens briefly for
     * the watch's forwarded log lines. Never throws (except cancellation).
     */
    private suspend fun recoverAndRefresh() {
        val pairing = pairingStore.get() ?: run {
            logger.i(tag, "cleanup: not paired; nothing to refresh")
            return
        }
        val connected = withTimeoutOrNull(cleanupConnectTimeoutMs) {
            runCatching { controlChannel.connect() }
                .onFailure { logger.w(tag, "cleanup: connect() threw ${it.javaClass.simpleName}") }
            true
        } ?: false
        val connection = controlChannel.connectionState.value
        logger.i(tag, "cleanup: reconnect ${if (connected) "done" else "timed out"}, state=${connection::class.simpleName}")
        if (connection !is ConnectionState.Connected) {
            logger.w(tag, "cleanup: watch not reachable; skipping STATS request")
            return
        }
        for (attempt in 1..cleanupPingAttempts) {
            if (requestStats(pairing.pairingId, attempt)) return
        }
        logger.w(tag, "cleanup: no STATS after $cleanupPingAttempts PING(s); watch report not refreshed")
    }

    /** Send one `PING` and wait for the matching `STATS`, then for log lines. True when STATS came. */
    private suspend fun requestStats(pairingId: String, attempt: Int): Boolean = coroutineScope {
        val events = Channel<ControlMessage>(Channel.UNLIMITED)
        // UNDISPATCHED: subscribed before the PING goes out, so a fast STATS is not missed.
        val collector = launch(start = CoroutineStart.UNDISPATCHED) {
            controlChannel.incoming
                .filter { (it is Stats && it.pairingId == pairingId) || it is WatchLogLine }
                .collect { events.trySend(it) }
        }
        // The SDK sometimes never calls back for a delivered message, so the send is not awaited.
        val send = launch { controlChannel.send(Ping(pairingId = pairingId)) }
        try {
            logger.i(tag, "cleanup: PING #$attempt sent, waiting for STATS")
            val gotStats = withTimeoutOrNull(cleanupStatsTimeoutMs) {
                while (events.receive() !is Stats) { /* log lines before STATS: keep waiting */ }
                true
            } ?: false
            if (!gotStats) {
                logger.w(tag, "cleanup: no STATS within ${cleanupStatsTimeoutMs}ms after PING #$attempt")
                return@coroutineScope false
            }
            logger.i(tag, "cleanup: STATS received; listening for watch log lines")
            var lines = 0
            withTimeoutOrNull(cleanupLogWindowMs) {
                while (withTimeoutOrNull(cleanupLogQuietMs) { events.receive() } != null) lines++
            }
            logger.i(tag, "cleanup: $lines watch message(s) after STATS")
            true
        } finally {
            collector.cancel()
            send.cancel()
        }
    }

    /**
     * Drive [state] from two merged progress sources and return the terminal [SyncState].
     *
     * 1. **Watch control-channel** `SYNC_STATUS` messages (the original source): authoritative for
     *    watch-reported errors and watch-reported completion.
     * 2. **Server-observed transfer** ([ServerTransferMonitor]): the actual bytes the watch pulls
     *    from the local HTTP server. This makes progress and speed visible **even when the watch
     *    never sends `SYNC_STATUS`** — the real-world failure mode where the UI was stuck on
     *    "Preparing".
     *
     * Precedence: a watch error is terminal immediately. Otherwise whichever source shows more
     * completed tracks wins the progress projection. Completion resolves ONLY when the watch
     * reports all tracks done: the server having sent every byte does not mean the watch stored
     * the files, and stopping the server then broke the watch's retries of a failed track.
     * Completion persists a [SyncSummary] (Req 6.3, 8.3).
     *
     * Timeouts: once the server has sent every file the watch gets [finalStatusTimeoutMs] to send
     * its final status; independently, [idleTimeoutMs] without any watch or server activity ends
     * the sync. Both end as [SyncState.Error] with a message pointing at "Refresh stats", where
     * the watch's own last-transfer report shows what it stored.
     *
     * @param serverUrl the bound LAN `http://ip:port`, forwarded onto each [SyncState.Running]
     *   so the UI can show it (Req 5.8).
     */
    private suspend fun collectStatuses(
        pairing: PairingRecord,
        syncId: String,
        totalTracks: Int,
        serverUrl: String,
        networkKind: LanKind? = null,
        manifestSend: Deferred<Result<Unit>>? = null
    ): SyncState {
        var terminal: SyncState? = null
        // True once the watch has shown it received the manifest (a SYNC_STATUS or file bytes).
        var watchActive = false
        // Last values seen from each source, so a progress emission from one doesn't erase the
        // richer picture from the other.
        var watchDone = 0
        var watchBytes = 0L
        var serverProgress: TransferProgress? = null
        // Server-progress throttle state (see the ProgressEvent.Server branch).
        var lastServerEmitMs = 0L
        var lastServerComplete = -1
        // Timeout state: last event from either source, and when the server finished sending.
        var lastActivityMs = System.currentTimeMillis()
        var serverDoneAtMs: Long? = null

        val watchEvents = controlChannel.incoming
            .filterIsInstance<SyncStatus>()
            .map<SyncStatus, ProgressEvent> { ProgressEvent.Watch(it) }
        val serverEvents = transferMonitor.progress
            .filterNotNull()
            .map<TransferProgress, ProgressEvent> { ProgressEvent.Server(it) }

        val ticks = flow<ProgressEvent> {
            while (true) {
                delay(timeoutTickMs)
                emit(ProgressEvent.Tick)
            }
        }

        val sendEvents = flow<ProgressEvent> {
            if (manifestSend != null) emit(ProgressEvent.ManifestSent(manifestSend.await()))
        }

        merge(watchEvents, serverEvents, ticks, sendEvents).collectUntil({ terminal != null }) { event ->
            when (event) {
                is ProgressEvent.ManifestSent -> {
                    val result = event.result
                    if (result.isSuccess) {
                        logger.i(tag, "SYNC_MANIFEST sent; awaiting SYNC_STATUS updates")
                    } else if (watchActive) {
                        logger.w(tag, "SYNC_MANIFEST send reported failure, but the watch is already syncing; continuing")
                    } else {
                        logger.w(tag, "SYNC_MANIFEST send failed: ${result.exceptionOrNull()?.javaClass?.simpleName}")
                        terminal = SyncState.Error(
                            result.exceptionOrNull()?.message
                                ?: "Could not reach the watch. Check the connection and try again."
                        )
                    }
                    return@collectUntil
                }

                is ProgressEvent.Tick -> {
                    val now = System.currentTimeMillis()
                    val doneAt = serverDoneAtMs
                    if (doneAt != null && now - doneAt > finalStatusTimeoutMs) {
                        logger.w(tag, "no final SYNC_STATUS ${now - doneAt}ms after the server sent everything")
                        terminal = SyncState.Error(
                            "All files were sent, but the watch did not confirm them. " +
                                "Tap Refresh stats to see what the watch stored."
                        )
                    } else if (now - lastActivityMs > idleTimeoutMs) {
                        logger.w(tag, "no watch/server activity for ${now - lastActivityMs}ms")
                        terminal = SyncState.Error(
                            "The watch stopped responding. Tap Refresh stats to see what it stored."
                        )
                    }
                    // A tick changes nothing on screen.
                    return@collectUntil
                }

                is ProgressEvent.Watch -> {
                    val status = event.status
                    if (status.pairingId != pairing.pairingId) {
                        logger.w(tag, "SYNC_STATUS ignored: pairingId mismatch (got=${status.pairingId})")
                        return@collectUntil
                    }
                    // A status from another run (typically the final status of a cancelled sync
                    // arriving after this one started). Null = older watch build: accepted.
                    if (status.syncId != null && status.syncId != syncId) {
                        logger.w(
                            tag,
                            "SYNC_STATUS ignored: from another sync run (syncId=${status.syncId}, " +
                                "current=$syncId, done=${status.done}/${status.total}, error=${status.error})"
                        )
                        return@collectUntil
                    }
                    // Only a status of THIS run counts as watch activity.
                    lastActivityMs = System.currentTimeMillis()
                    watchActive = true
                    val total = if (status.total > 0) status.total else totalTracks
                    logger.i(
                        tag,
                        "SYNC_STATUS: done=${status.done}/${total} bytes=${status.bytesDone}" +
                            (status.error?.let { " error=$it" } ?: "")
                    )
                    if (status.error != null) {
                        logger.w(tag, "watch reported error -> terminal Error")
                        terminal = SyncState.Error(status.error!!)
                        return@collectUntil
                    }
                    watchDone = status.done
                    watchBytes = status.bytesDone
                    if (total > 0 && status.done >= total) {
                        terminal = complete(done = status.done, total = total, status = status)
                        return@collectUntil
                    }
                }

                is ProgressEvent.Server -> {
                    lastActivityMs = System.currentTimeMillis()
                    if (event.progress.bytesServed > 0) watchActive = true
                    serverProgress = event.progress
                    val p0 = event.progress
                    // Throttle: the monitor emits on every ~4 KB chunk. Projecting each one meant a
                    // log line + notification update hundreds of times per second (Android started
                    // shedding notifications, UI dropped frames). Only project when a track finished
                    // or SERVER_PROGRESS_INTERVAL_MS has passed; completion is still checked below.
                    val now = System.currentTimeMillis()
                    val trackFinished = p0.tracksComplete != lastServerComplete
                    val allDone = p0.tracksTotal > 0 && p0.tracksComplete >= p0.tracksTotal
                    if (!trackFinished && !allDone && now - lastServerEmitMs < SERVER_PROGRESS_INTERVAL_MS) {
                        return@collectUntil
                    }
                    lastServerEmitMs = now
                    lastServerComplete = p0.tracksComplete
                    logger.i(
                        tag,
                        "server transfer: complete=${event.progress.tracksComplete}/${event.progress.tracksTotal} " +
                            "bytes=${event.progress.bytesServed}" +
                            (event.progress.speedBytesPerSec?.let { " speed=${it}B/s" } ?: "")
                    )
                    val p = event.progress
                    if (p.tracksTotal > 0 && p.tracksComplete >= p.tracksTotal && serverDoneAtMs == null) {
                        // Everything was sent; keep the server up until the watch confirms (the
                        // watch may still retry a track it failed to store).
                        serverDoneAtMs = System.currentTimeMillis()
                        logger.i(tag, "server sent every track; waiting for the watch's final status")
                    }
                }
            }

            // Project merged progress: take whichever source shows more completed tracks / more
            // bytes, and enrich with server-observed total/speed/current-track when available.
            val sp = serverProgress
            val tracksDone = maxOf(watchDone, sp?.tracksComplete ?: 0)
            val bytesSent = maxOf(watchBytes, sp?.bytesServed ?: 0L)
            publish(SyncState.Running(
                tracksDone = tracksDone,
                tracksTotal = sp?.tracksTotal?.takeIf { it > 0 } ?: totalTracks,
                bytesSent = bytesSent,
                bytesTotal = sp?.bytesTotal,
                currentTrackTitle = sp?.currentTrackTitle,
                speedBytesPerSec = sp?.speedBytesPerSec,
                serverUrl = serverUrl, // Req 5.8: surface the LAN address to the UI.
                networkKind = networkKind
            ))
        }

        if (terminal == null) {
            logger.w(tag, "progress stream ended with no terminal status")
        }
        return terminal ?: SyncState.Error("The watch stopped reporting progress.")
    }

    /** Persist a success [SyncSummary] and build the terminal [SyncState.Completed] (Req 6.3, 8.3). */
    private suspend fun complete(done: Int, total: Int, status: SyncStatus? = null): SyncState {
        // A newer watch reports what it really stored this run; tracks it failed or skipped then
        // count as skipped instead of synced.
        val notStored = (status?.failed ?: 0) + (status?.skipped ?: 0)
        val synced = (done - notStored).coerceAtLeast(0)
        val summary = SyncSummary(
            syncedCount = synced,
            skippedCount = (total - synced).coerceAtLeast(0),
            removedCount = 0,
            lastSyncAt = System.currentTimeMillis(),
            error = null
        )
        summaryStore.save(summary)
        logger.i(tag, "sync COMPLETE: synced=${summary.syncedCount} skipped=${summary.skippedCount}")
        return SyncState.Completed(summary)
    }

    /** Apply a terminal/intermediate [next] state and return it, for `return transition(...)`. */
    private fun transition(next: SyncState): SyncState {
        publish(next)
        return next
    }

    /**
     * Write [next] to [state] unless a cancel clean-up is running: the cancelled sync must not
     * replace [SyncState.CleaningUp] (a terminal value would also make the foreground service stop
     * and kill the clean-up). [cancelSync] writes its own states directly.
     */
    private fun publish(next: SyncState) {
        if (cleaningUp.get()) {
            logger.i(tag, "state ${next::class.simpleName} dropped: clean-up after cancel is running")
            return
        }
        _state.value = next
    }

    /** Stop the server and clear the active session (Req 5.6); best-effort, never throws. */
    private suspend fun stopServerAndClearSession() {
        runCatching { httpServer.stop() }
        sessionHolder.clear()
        transferMonitor.reset()
    }
}

/**
 * Collect this flow, invoking [action] for each value, stopping once [stop] returns true
 * (checked after each [action]). A small helper so [SyncOrchestrator] can terminate collection
 * on a terminal status without throwing to break the `collect`.
 */
private suspend inline fun <T> Flow<T>.collectUntil(
    crossinline stop: () -> Boolean,
    crossinline action: suspend (T) -> Unit
) {
    try {
        collect { value ->
            action(value)
            if (stop()) throw StopCollection
        }
    } catch (_: StopCollection) {
        // normal termination
    }
}

/**
 * A unified progress event merged from the two sources [SyncOrchestrator.collectStatuses]
 * listens to: watch-reported [SyncStatus] messages and server-observed [TransferProgress].
 */
private sealed interface ProgressEvent {
    data class Watch(val status: SyncStatus) : ProgressEvent
    data class Server(val progress: TransferProgress) : ProgressEvent
    /** Periodic timeout check. */
    data object Tick : ProgressEvent
    /** The SYNC_MANIFEST send finished (it may never, see [SyncOrchestrator.startSync]). */
    data class ManifestSent(val result: Result<Unit>) : ProgressEvent
}

/** Sentinel used by [collectUntil] to break out of a `collect` without surfacing an error. */
private object StopCollection : Throwable() {
    private fun readResolve(): Any = StopCollection
    override fun fillInStackTrace(): Throwable = this
}
