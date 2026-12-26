package io.github.lordofpolls.shellwave.ssh

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.os.VibrationEffect
import android.os.VibratorManager
import android.util.Log
import androidx.core.app.NotificationCompat
import com.termux.terminal.TerminalEmulator
import com.termux.terminal.TerminalOutput
import com.termux.terminal.TerminalSessionClient
import io.github.lordofpolls.shellwave.R
import io.github.lordofpolls.shellwave.core.prefs.BellMode
import io.github.lordofpolls.shellwave.core.prefs.BellPreferences
import io.github.lordofpolls.shellwave.core.prefs.PrivacyPreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import net.schmizz.sshj.SSHClient
import net.schmizz.sshj.common.StreamCopier
import net.schmizz.sshj.connection.ConnectionException
import net.schmizz.sshj.connection.channel.direct.LocalPortForwarder
import net.schmizz.sshj.connection.channel.direct.Parameters
import net.schmizz.sshj.connection.channel.direct.Session
import net.schmizz.sshj.connection.channel.forwarded.RemotePortForwarder
import net.schmizz.sshj.connection.channel.forwarded.SocketForwardingConnectListener
import net.schmizz.sshj.sftp.FileAttributes
import net.schmizz.sshj.sftp.FileMode
import net.schmizz.sshj.sftp.OpenMode
import net.schmizz.sshj.sftp.RenameFlags
import net.schmizz.sshj.sftp.SFTPFileTransfer
import net.schmizz.sshj.transport.verification.HostKeyVerifier
import net.schmizz.sshj.xfer.FileTransfer
import net.schmizz.sshj.xfer.TransferListener
import java.io.Closeable
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.EnumSet
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

private const val LOG_TAG = "SshConnection"
private const val READ_BUFFER_SIZE = 4096

/** See `SshConnection.onBell`. */
private const val BELL_CHANNEL_ID = "bell"
private const val BELL_NOTIFICATION_ID = 2
private const val BELL_VIBRATION_MS = 150L

/**
 * The line sent as a resilient session's first input.
 *
 * It tests `command -v tmux` first so a missing binary explains itself and leaves the login shell
 * running, instead of showing an empty terminal or a "tmux: not found" that reads as a broken
 * connection. `new -A` is the only invocation correct both times: plain `new` fails once the
 * session exists, which is the reattach-after-reconnect case, and plain `attach` fails on the first
 * connection. `exec` replaces the login shell instead of leaving it as a parent, so exiting tmux
 * does not strand an orphan behind it.
 *
 * The session name is not per-host, so it is a well-known one the user can attach to by hand from any
 * other terminal: `shellwave` for a host's first session, `shellwave-N` for its [slot] N above that,
 * so concurrent sessions don't mirror each other.
 */
internal fun resilientSessionBootstrap(slot: Int): String {
    val name = if (slot > 1) "shellwave-$slot" else "shellwave"
    return "command -v tmux >/dev/null 2>&1 && exec tmux new -A -s $name || " +
            "echo '[shellwave] tmux not found on this host - staying in a plain shell.'"
}

/**
 * One SSH connection driving one [TerminalEmulator]. Owns the sshj session and shell plus the
 * reader coroutine feeding shell output into the emulator; several coexist under [SessionManager].
 * Host key verification is mandatory: see [connect].
 *
 * TerminalEmulator and [com.termux.terminal.TerminalBuffer] have no internal synchronisation, since
 * upstream assumes a single-threaded caller, so every call into `emulator` - `render` in the draw
 * phase included - is confined to [Dispatchers.Main], and socket I/O stays on [Dispatchers.IO] or
 * throws `NetworkOnMainThreadException`.
 *
 * [onDisconnected] fires once from the reader coroutine when the shell's input stream ends:
 * `clean = true` for a normal EOF, `clean = false` for an `IOException`, covering network loss and
 * sshj's keepalive giving up. It is suppressed when [disconnect] came first.
 */
open class SshConnection(
    private val scope: CoroutineScope,
    private val context: Context,
    private val onDisconnected: (clean: Boolean) -> Unit = {},
    /**
     * Fires when a running local or dynamic forward's accept loop ends on its own - `error == null` for
     * a deliberate [stopForward]/[stopAllForwards] call (closing the [ServerSocket] ends both
     * [serveForward] and Socks5Forwarder.listen normally), or non-null for a genuine runtime failure. Not
     * fired for [startLocalForward]/[startRemoteForward]/[startDynamicForward] themselves failing to
     * start in the first place: that is reported synchronously via their `Result`, which is all
     * `SessionManager.startForwardInternal` needs for that case.
     */
    private val onForwardStopped: (forwardId: Long, error: String?) -> Unit = { _, _ -> },
    private val onAgentForwardingRefused: () -> Unit = {},
) : TerminalOutput() {

    // Owns `ssh` and every jump client connect() dials, so disconnect() also stops a connect() still
    // in flight.
    private val chain = ProxyChain()
    // Not built until connect(), which alone knows the legacy switch: the algorithm lists are fixed at
    // construction. IOException so that anything arriving earlier fails the way a dropped session does.
    @Volatile
    private var client: SSHClient? = null
    private val ssh: SSHClient get() = client ?: throw IOException("Not connected")
    private var session: Session? = null
    @Volatile
    private var shell: Session.Shell? = null
    private var readerJob: Job? = null
    private val closing = AtomicBoolean(false)

    @Volatile
    private var agentKeys: List<AgentKey> = emptyList()
    @Volatile
    private var agentHost = ""
    @Volatile
    private var agentOpener: AgentChannelOpener? = null
    private val agentJobs = ConcurrentHashMap.newKeySet<Job>()
    private val agentChannels = ConcurrentHashMap.newKeySet<AgentChannel>()

    // Keyed by PortForwardEntity.id rather than bind port, since SessionManager always addresses a
    // forward by its stored row id.
    // The listening socket and not sshj's LocalPortForwarder, whose close() interrupts the pooled
    // thread running it.
    private val localForwarders = ConcurrentHashMap<Long, ServerSocket>()
    private val remoteForwards = ConcurrentHashMap<Long, RemotePortForwarder.Forward>()

    private val dynamicForwarders = ConcurrentHashMap<Long, Socks5Forwarder>()

    // Guards registration against a teardown that has already swept the maps.
    private val forwardLock = Any()
    private var forwardsStopped = false

    // The SFTP client, or nothing on the SCP fallback path - SCPFileTransfer opens and closes its
    // own Session per call and exposes no handle to interrupt early, so a cancelled SCP copy only
    // stops at its next progress report. Closing this from another thread aborts a blocked SFTP read/write, which
    // makes a transfer cancellable at all: marking the coroutine cancelled alone would never be
    // noticed by a purely-blocking sshj call.
    @Volatile
    private var activeTransfer: Closeable? = null

    // write()'s dispatch target (see write() below) - a per-connection single-worker view of
    // Dispatchers.IO over a shared one, so ordering is only guaranteed within this connection's own
    // writes and one session's slow write can't head-of-line block another session's.
    private val writeDispatcher = Dispatchers.IO.limitedParallelism(1)

    lateinit var emulator: TerminalEmulator
        private set

    /** Null until [connect] has finished allocating the PTY. */
    val emulatorOrNull: TerminalEmulator?
        get() = if (::emulator.isInitialized) emulator else null

    // Bumped by the reader coroutine on every batch of shell output. The terminal UI collects this
    // to know when to redraw, coalesced to its own frame cadence: see feature/session.
    private val _outputTick = MutableStateFlow(0)
    val outputTick: StateFlow<Int> = _outputTick

    // Optional session log: every byte the reader loop feeds the emulator also goes here, raw. Set
    // via [startLogging], cleared on a write failure ([SessionLogSink] reports that once) or by
    // [closeLogging].
    @Volatile
    private var logSink: SessionLogSink? = null

    // Never call into a sink while holding this: its failure callback takes this lock while holding
    // the sink's monitor, so the reverse order deadlocks.
    private val logLock = Any()

    private val _isLogging = MutableStateFlow(false)
    val isLogging: StateFlow<Boolean> = _isLogging

    /**
     * [onFailure] fires at most once, when writing, flushing or closing [out] fails, including after
     * this log was stopped or replaced: its end is lost either way.
     */
    fun startLogging(out: OutputStream, onFailure: () -> Unit) {
        closeLogging()
        lateinit var sink: SessionLogSink
        sink = SessionLogSink(out) {
            detachLogSink(sink)
            onFailure()
        }
        synchronized(logLock) {
            logSink = sink
            _isLogging.value = true
        }
    }

    private fun detachLogSink(expected: SessionLogSink? = null): SessionLogSink? =
        synchronized(logLock) {
            val sink = logSink
            if (sink == null || (expected != null && sink !== expected)) return null
            logSink = null
            _isLogging.value = false
            sink
        }

    fun stopLogging() = closeLogging()

    /**
     * Idempotent, and the one place every session-end path routes through: [disconnect] calls it
     * directly for an explicit close, and the reader loop's `finally` calls it again for a drop it
     * detects itself - a clean EOF or an IOException - which never goes through [disconnect] at
     * all (see [SessionManager.handleDisconnected]'s clean-exit branch). A log must not outlive the
     * session it belongs to either way.
     */
    private fun closeLogging() {
        val sink = detachLogSink() ?: return
        scope.launch(Dispatchers.IO) { sink.close() }
    }

    // Set once, before emulator construction, by connect()'s cursorStyle parameter. Like scrollback
    // depth, TerminalEmulator only queries this callback at construction (and on reset()), so
    // changing the setting while a session is open has no live effect on it. @Volatile rather than
    // Compose state: sessionClient runs on whatever thread calls into the emulator.
    @Volatile
    private var cursorStyleOverride: Int? = null

    private val sessionClient =
        object : TerminalSessionClient {
            override fun onTerminalCursorStateChange(state: Boolean) {}

            override fun getTerminalCursorStyle(): Int? = cursorStyleOverride

            override fun logError(tag: String, message: String) {
                Log.e(tag, message)
            }

            override fun logWarn(tag: String, message: String) {
                Log.w(tag, message)
            }

            override fun logInfo(tag: String, message: String) {
                Log.i(tag, message)
            }

            override fun logDebug(tag: String, message: String) {
                Log.d(tag, message)
            }

            override fun logVerbose(tag: String, message: String) {
                Log.v(tag, message)
            }
        }

    /** For connect(), and for tests that forward without a server. */
    internal fun createClient(allowLegacyAlgorithms: Boolean) {
        client = newSshClient(chain, allowLegacyAlgorithms)
    }

    /**
     * Connect, verify the host key, authenticate, allocate a PTY and start a shell. Suspends until the
     * shell is ready. [hostKeyVerifier] has no default, because there is no accept-all fallback
     * anywhere in this codebase.
     *
     * [cursorStyle] is applied once, here; see [cursorStyleOverride] for why a later settings change
     * leaves an open session alone. [transcriptRows] goes straight to [TerminalEmulator], which quietly
     * clamps it to `[100, 50000]` and reads `null` as 2000, so an invalid value has to be caught in the
     * settings UI to be caught visibly at all.
     *
     * A resilient session ([resilientSlot] non-null) gets [resilientSessionBootstrap] written to the shell's stdin rather than
     * run as a different exec target, which keeps [shell] a Session.Shell with `changeWindowDimensions`
     * - [Session.Command] has no such method. It also puts the line in the scrollback as though typed,
     * so the fallback to a plain shell is visible.
     *
     * [agentKeys] are forwarded to the server only if it accepts the request; a refusal connects
     * without them. The list is copied on entry because the serve loops read it off the UI thread.
     *
     * `open`, with [disconnect]/[stopAllForwards]: SessionManagerTest substitutes a fake that never
     * touches a real socket, since driving these for real would need a live SSH server.
     */
    internal open suspend fun connect(
        host: String,
        port: Int,
        username: String,
        authMethod: AuthMethod,
        hostKeyVerifier: HostKeyVerifier,
        cols: Int,
        rows: Int,
        resilientSlot: Int? = null,
        cursorStyle: Int? = null,
        cursorBlink: Boolean = false,
        transcriptRows: Int? = null,
        hops: List<ProxyHop> = emptyList(),
        agentKeys: List<AgentKey> = emptyList(),
        allowLegacyAlgorithms: Boolean,
        onProgress: (hop: Int, step: ConnectStep) -> Unit = { _, _ -> },
    ) {
        cursorStyleOverride = cursorStyle
        createClient(allowLegacyAlgorithms)
        withContext(Dispatchers.IO) {
            // Connect + authenticate is shared with ScriptRunner's headless capture. Everything
            // below (PTY, shell, reader loop) is interactive-only.
            connectChainAndAuthenticate(
                chain,
                ssh,
                hops,
                host,
                port,
                username,
                authMethod,
                hostKeyVerifier,
                signOwner = this@SshConnection,
                onProgress = onProgress,
            )
            onProgress(hops.size, ConnectStep.OPENING_SHELL)

            // Everything below runs on an authenticated transport nobody else owns yet. A failure here
            // would otherwise leave it, its shell and any forwarded agent live until Retry or tab close.
            try {
                val newSession: Session =
                    if (agentKeys.isEmpty()) {
                        ssh.startSession()
                    } else {
                        AgentForwardingSession(ssh.connection, ssh.remoteCharset).also { it.open() }
                    }
                session = newSession
                newSession.allocatePTY("xterm-256color", cols, rows, 0, 0, emptyMap())
                if (newSession is AgentForwardingSession) offerAgent(newSession, agentKeys.toList(), host)
                val newShell = newSession.startShell()
                shell = newShell

                // On Main like every other TerminalEmulator access. Nothing else touches `emulator`
                // until this returns, so construction alone wouldn't race; keeping it here leaves no
                // exception to remember.
                withContext(Dispatchers.Main) {
                    emulator = TerminalEmulator(
                        this@SshConnection,
                        cols,
                        rows,
                        0,
                        0,
                        transcriptRows,
                        sessionClient
                    )
                    // The engine has no blink timer: this only sets whether the cursor should blink.
                    // SessionsScreen drives the on/off schedule.
                    emulator.setCursorBlinkingEnabled(cursorBlink)
                    val banner = bannerForTerminal(ssh.userAuth.banner).toByteArray(Charsets.UTF_8)
                    emulator.append(banner, banner.size)
                }

                if (resilientSlot != null) {
                    val bootstrap = (resilientSessionBootstrap(resilientSlot) + "\n").toByteArray(Charsets.UTF_8)
                    newShell.outputStream.write(bootstrap)
                    newShell.outputStream.flush()
                }

                readerJob = scope.launch(Dispatchers.IO) {
                    val buffer = ByteArray(READ_BUFFER_SIZE)
                    val input = newShell.inputStream
                    try {
                        while (isActive) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            // withContext suspends until the Main-thread append completes, so reusing
                            // `buffer` next iteration is safe.
                            withContext(Dispatchers.Main) { emulator.append(buffer, read) }
                            logSink?.write(buffer, 0, read)
                            _outputTick.value++
                        }
                        if (!closing.get()) onDisconnected(true)
                    } catch (e: IOException) {
                        Log.i(LOG_TAG, "reader stopped: ${e.message}")
                        if (!closing.get()) onDisconnected(false)
                    } finally {
                        // Every path the reader loop can leave by - clean EOF, a socket IOException, or
                        // being cancelled out from under a blocked read by disconnect() - funnels
                        // through here, so this is the one place logging is guaranteed to stop with the
                        // session, not just on an explicit disconnect().
                        closeLogging()
                        endAgentForwarding()
                    }
                }
            } catch (t: Throwable) {
                disconnect()
                throw t
            }
        }
    }

    // The opener is attached before the request so a channel the server opens straight after
    // accepting cannot arrive unhandled. `closing` is rechecked after attaching because a
    // disconnect() that ran before agentOpener was set had nothing to forget.
    private fun offerAgent(forwarding: AgentForwardingSession, keys: List<AgentKey>, host: String) {
        agentKeys = keys
        agentHost = host
        val opener = AgentChannelOpener(ssh.connection, ::serveAgentChannel)
        agentOpener = opener
        ssh.connection.attach(opener)
        if (closing.get()) {
            endAgentForwarding()
            throw IOException("Connection closed while connecting")
        }
        try {
            forwarding.requestAgentForwarding()
        } catch (e: ConnectionException) {
            Log.i(LOG_TAG, "agent forwarding refused: ${e.message}")
            endAgentForwarding()
            onAgentForwardingRefused()
        }
    }

    // Throwing makes AgentChannelOpener send an open failure, which is how a channel arriving after
    // teardown is turned away.
    private fun serveAgentChannel(channel: AgentChannel) {
        agentChannels.add(channel)
        if (agentOpener == null || closing.get()) {
            agentChannels.remove(channel)
            throw IOException("agent forwarding has ended")
        }
        val keys = agentKeys
        // ponytail: no read timeout, so a channel the server opens and never writes to holds one IO
        // thread until disconnect; MAX_AGENT_CHANNELS bounds that. sshj's channelReadTimeoutMs is
        // per SSHClient and would time out the idle shell too, so the upgrade is a per-channel
        // watchdog that closes the channel.
        val job = scope.launch(Dispatchers.IO) {
            try {
                serveAgent(channel.inputStream, channel.outputStream, keys, ssh.transport.config, ::confirmAgentSignature)
            } finally {
                agentChannels.remove(channel)
                // After teardown, endAgentForwarding() has already queued this channel's close.
                if (!closing.get()) runCatching { channel.close() }
            }
        }
        agentJobs.add(job)
        job.invokeOnCompletion { agentJobs.remove(job) }
    }

    private fun confirmAgentSignature(key: AgentKey): SignRefusal? {
        val approval = key.signApproval ?: return null
        if (agentKeys.isEmpty()) return SignRefusal.CANCELLED
        return approval.gate.confirm(
            this,
            SignPrompt(
                "$agentHost wants to use ${key.label}",
                "Forwarded SSH agent",
                "A program on that host asked to sign. This could log in somewhere else or sign data such as a git commit. Approve only if you just ran ssh or git there.",
                "Refuse",
            ),
        )
    }

    // Forget before cancelling, or a channel can arrive mid-teardown and start a loop nothing will
    // cancel. Cancelling a job cannot interrupt a loop blocked in a channel read, and a reader that
    // ends on a clean EOF never reaches chain.disconnect(), so the serve loops are ended here.
    // Closing the input stream is a local EOF that frees the read at once; channel.close() alone
    // waits for the peer's reply, which a hostile server can withhold. If the server then sends more
    // on that channel, sshj fails the transport: harmless at teardown, and on the refusal path only a
    // server that opened a channel before refusing can trigger it, ending its own session.
    private fun endAgentForwarding() {
        agentOpener?.let { runCatching { ssh.connection.forget(it) } }
        agentOpener = null
        val gate = agentKeys.firstNotNullOfOrNull { it.signApproval }?.gate
        agentKeys = emptyList()
        gate?.cancel(this)
        agentJobs.forEach { it.cancel() }
        ArrayList(agentChannels).also { agentChannels.clear() }.forEach { channel ->
            runCatching { channel.inputStream.close() }
            scope.launch(Dispatchers.IO) { runCatching { channel.close() } }
        }
    }

    // TerminalOutput.write is called synchronously from UI-thread callbacks but is a plain void
    // method, so the socket write is dispatched here instead of blocking the caller and throwing
    // NetworkOnMainThreadException.
    //
    // writeDispatcher and not bare Dispatchers.IO, because the IO pool gives no FIFO guarantee across
    // independently launched coroutines: two keystrokes a moment apart could write out of order.
    // write() is always called from Main, so calls enqueue in order, and limitedParallelism(1) runs
    // one at a time.
    override fun write(data: ByteArray, offset: Int, count: Int) {
        val copy = data.copyOfRange(offset, offset + count)
        scope.launch(writeDispatcher) {
            val out = shell?.outputStream ?: run {
                Log.w(LOG_TAG, "write dropped: shell not open (${copy.size} bytes)")
                return@launch
            }
            try {
                out.write(copy)
                out.flush()
            } catch (e: IOException) {
                Log.w(LOG_TAG, "write failed: ${e.message}")
            }
        }
    }

    override fun titleChanged(oldTitle: String?, newTitle: String?) {}

    // TerminalEmulator's route for an OSC 52 request from the remote app (tmux's `set-clipboard`).
    // The user's own Copy actions must call copyToClipboard, which the switch doesn't gate.
    override fun onCopyTextToClipboard(text: String?) {
        if (PrivacyPreferences.remoteClipboardAllowed(context)) copyToClipboard(text)
    }

    fun copyToClipboard(text: String?) {
        if (text.isNullOrEmpty()) return
        val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return
        clipboard.setPrimaryClip(ClipData.newPlainText("terminal", text))
    }

    // Only the overlay's Paste action calls this; no OSC sequence triggers it from the remote side.
    // The clipboard read lives here so there is one place that knows how to read it, mirroring
    // copyToClipboard. emulator.paste() goes down the same write path as typed input.
    override fun onPasteTextFromClipboard() {
        val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return
        val clip = clipboard.primaryClip ?: return
        if (clip.itemCount == 0) return
        val text = clip.getItemAt(0).coerceToText(context)?.toString() ?: return
        if (text.isNotEmpty() && ::emulator.isInitialized) emulator.paste(text)
    }

    // A plain SharedPreferences read, so no dispatcher hop despite running on Main.
    override fun onBell() {
        when (BellPreferences.get(context)) {
            BellMode.SILENT -> {}
            BellMode.VIBRATE -> vibrateForBell()
            BellMode.NOTIFY -> notifyForBell()
        }
    }

    private fun vibrateForBell() {
        val vibrator =
            context.getSystemService(VibratorManager::class.java)?.defaultVibrator ?: return
        vibrator.vibrate(
            VibrationEffect.createOneShot(
                BELL_VIBRATION_MS,
                VibrationEffect.DEFAULT_AMPLITUDE
            )
        )
    }

    // The one call needing POST_NOTIFICATIONS, which MainActivity asks for after the first connection. Denied,
    // notify() still doesn't throw on API 33+; it just shows nothing.
    private fun notifyForBell() {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(BELL_CHANNEL_ID) == null) {
            val channel = NotificationChannel(
                BELL_CHANNEL_ID,
                "Terminal bell",
                NotificationManager.IMPORTANCE_DEFAULT
            )
            channel.description = "Alerts when a connected session rings the terminal bell."
            manager.createNotificationChannel(channel)
        }
        val notification =
            NotificationCompat.Builder(context, BELL_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_shellwave)
                .setContentTitle("Terminal bell")
                .setContentText("A connected session rang the bell.")
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .build()
        manager.notify(BELL_NOTIFICATION_ID, notification)
    }

    // An OSC colour change is already visible without anything here: that sequence only arrives as
    // part of a read() the reader loop already ticks for. notifyColorsChanged() below is a separate
    // entry point for this class's own callers.
    override fun onColorsChanged() {}

    /**
     * Forces a redraw after [SessionManager.applyColorScheme] changed this session's live colours.
     * Mutating `emulator.mColors.mCurrentColors` in place is invisible to Compose otherwise.
     */
    fun notifyColorsChanged() {
        _outputTick.value++
    }

    suspend fun resize(cols: Int, rows: Int, cellWidthPixels: Int, cellHeightPixels: Int) {
        if (!::emulator.isInitialized) return
        if (cols == emulator.mColumns && rows == emulator.mRows) return
        // resize() throws below 2x2, and a fold transition can transiently measure a near-zero
        // pane.
        if (cols < 2 || rows < 2) return
        // emulator.resize() mutates TerminalBuffer and must stay on Main. changeWindowDimensions()
        // is a blocking socket write and must not be, or it throws NetworkOnMainThreadException.
        withContext(Dispatchers.Main) {
            emulator.resize(cols, rows, cellWidthPixels, cellHeightPixels)
        }
        // TerminalEmulator wants per-cell pixel size for CSI window-report replies; sshj wants the
        // total, which servers generally ignore in favour of cols/rows. Matching allocatePTY's 0,
        // 0.
        try {
            withContext(Dispatchers.IO) {
                shell?.changeWindowDimensions(cols, rows, 0, 0)
            }
        } catch (e: IOException) {
            Log.w(LOG_TAG, "changeWindowDimensions failed: ${e.message}")
        }
    }

    /**
     * [closing] is set first so the reader loop's own exit, EOF or IOException provoked by the teardown
     * below, doesn't turn around and report itself as a surprise disconnect.
     *
     * Callers reach this from a Compose onClick on the main thread and must not block, and the teardown
     * is blocking socket I/O, so the work goes to `Dispatchers.IO` like [write]'s. Without that,
     * `chain.disconnect()` throws `NetworkOnMainThreadException`, [runCatching] swallows it, and the
     * socket is never closed: the app drops the session from its UI while the server keeps the TCP
     * connection and its shell alive indefinitely.
     */
    open fun disconnect() {
        closing.set(true)
        readerJob?.cancel()
        endAgentForwarding()
        // Eager, for a prompt "Stop logging"-on-close; the reader loop's own `finally` closes it
        // too (idempotent) for the case a blocked read doesn't unblock until chain.disconnect() below
        // actually tears down the socket.
        closeLogging()
        scope.launch(Dispatchers.IO) {
            stopAllForwards()
            // Nulled before closing, not after, so a write racing this sees the logged null branch
            // in write() for the whole window rather than an IOException on a stream that's already
            // being torn down.
            val s = shell
            shell = null
            runCatching { s?.close() }
            runCatching { session?.close() }
            chain.disconnect()
        }
    }

    /**
     * sshj's own [SSHClient.newLocalPortForwarder], whose constructor takes an already-bound
     * ServerSocket, so the only hand-rolled part is the bind.
     *
     * [bindAddress] is caller-resolved: a blank or `"0.0.0.0"` value is already a deliberate choice by
     * the time it arrives. A synchronous bind failure comes back as `Result.failure` rather than being
     * thrown across a coroutine boundary.
     *
     * [LocalPortForwarder.listen] blocks forever once bound, so it gets its own child coroutine on
     * [scope] instead of a leaked raw `Thread`. [onForwardStopped] fires when that loop ends, whether
     * from a deliberate [stopForward] or a genuine `IOException`.
     */
    open suspend fun startLocalForward(
        forwardId: Long,
        bindAddress: String,
        bindPort: Int,
        targetHost: String,
        targetPort: Int
    ): Result<Unit> =
        withContext(Dispatchers.IO) {
            val serverSocket = ForwardServerSocket()
            try {
                serverSocket.reuseAddress = true
                serverSocket.bind(InetSocketAddress(bindAddress, bindPort))
                val forwarder = ssh.newLocalPortForwarder(
                    Parameters(
                        bindAddress,
                        bindPort,
                        targetHost,
                        targetPort
                    ), serverSocket
                )
                register { localForwarders[forwardId] = serverSocket }
                scope.launch(Dispatchers.IO) {
                    try {
                        // sshj interrupts the thread it is given on close, so it gets one that never runs.
                        val neverStarted = Thread()
                        serveForward(serverSocket, { ssh.transport.isRunning }) { forwarder.listen(neverStarted) }
                        if (!localForwarders.superseded(forwardId, serverSocket)) onForwardStopped(forwardId, null)
                    } catch (e: IOException) {
                        Log.w(LOG_TAG, "local forward $forwardId stopped: ${e.message}")
                        if (!localForwarders.superseded(forwardId, serverSocket)) {
                            onForwardStopped(forwardId, e.message ?: "Forward stopped unexpectedly")
                        }
                    } finally {
                        runCatching { serverSocket.close() }
                        localForwarders.remove(forwardId, serverSocket)
                    }
                }
                Result.success(Unit)
            } catch (e: IOException) {
                runCatching { serverSocket.close() }
                Result.failure(e)
            } catch (e: IllegalArgumentException) {
                runCatching { serverSocket.close() }
                Result.failure(e)
            }
        }

    private fun register(add: () -> Unit) = synchronized(forwardLock) {
        if (forwardsStopped) throw IOException("Connection closed")
        add()
    }

    /**
     * No accept loop here: [RemotePortForwarder.bind] sends the `tcpip-forward` global request, and
     * once acknowledged, incoming `forwarded-tcpip` channels go straight to the
     * [SocketForwardingConnectListener] registered here.
     *
     * `bind`/`cancel` are blocking round-trips, so this runs on Dispatchers.IO too. A server refusing
     * to listen on [bindPort] surfaces as `Result.failure`.
     */
    suspend fun startRemoteForward(
        forwardId: Long,
        bindAddress: String,
        bindPort: Int,
        targetHost: String,
        targetPort: Int
    ): Result<Unit> =
        withContext(Dispatchers.IO) {
            try {
                val forward =
                    ssh.remotePortForwarder.bind(
                        RemotePortForwarder.Forward(bindAddress, bindPort),
                        SocketForwardingConnectListener(InetSocketAddress(targetHost, targetPort)),
                    )
                try {
                    register { remoteForwards[forwardId] = forward }
                } catch (e: IOException) {
                    runCatching { ssh.remotePortForwarder.cancel(forward) }
                    throw e
                }
                Result.success(Unit)
            } catch (e: IOException) {
                Result.failure(e)
            } catch (e: IllegalArgumentException) {
                Result.failure(e)
            }
        }

    /**
     * No `targetHost`/`targetPort`: a SOCKS5 listener has no fixed target, and each accepted
     * connection's destination comes from its own CONNECT request.
     */
    suspend fun startDynamicForward(
        forwardId: Long,
        bindAddress: String,
        bindPort: Int
    ): Result<Unit> =
        withContext(Dispatchers.IO) {
            val serverSocket = ServerSocket()
            try {
                serverSocket.reuseAddress = true
                serverSocket.bind(InetSocketAddress(bindAddress, bindPort))
                val forwarder = Socks5Forwarder(ssh, serverSocket, scope)
                register { dynamicForwarders[forwardId] = forwarder }
                scope.launch(Dispatchers.IO) {
                    try {
                        forwarder.listen()
                        onForwardStopped(forwardId, null)
                    } catch (e: IOException) {
                        Log.w(LOG_TAG, "dynamic forward $forwardId stopped: ${e.message}")
                        onForwardStopped(forwardId, e.message ?: "Forward stopped unexpectedly")
                    } finally {
                        forwarder.close()
                        dynamicForwarders.remove(forwardId, forwarder)
                    }
                }
                Result.success(Unit)
            } catch (e: IOException) {
                runCatching { serverSocket.close() }
                Result.failure(e)
            } catch (e: IllegalArgumentException) {
                runCatching { serverSocket.close() }
                Result.failure(e)
            }
        }

    /** A no-op if [forwardId] isn't currently active. */
    suspend fun stopForward(forwardId: Long) {
        withContext(Dispatchers.IO) {
            localForwarders.remove(forwardId)?.let { runCatching { it.close() } }
            remoteForwards.remove(forwardId)
                ?.let { forward -> runCatching { ssh.remotePortForwarder.cancel(forward) } }
            dynamicForwarders.remove(forwardId)?.let { runCatching { it.close() } }
        }
    }

    /**
     * Called from [disconnect], and separately by [SessionManager.handleDisconnected] the moment an
     * unclean drop is detected, without waiting for the backoff delay: a local [ServerSocket] is
     * independent of this connection's transport, so it stays bound, and its port occupied, until
     * something explicitly closes it.
     *
     * Blocking and not suspend, so it is callable from a context already on `Dispatchers.IO` without
     * another hop. [RemotePortForwarder.cancel] on a dead transport is expected to throw; the point
     * here is only to forget about it locally.
     */
    open fun stopAllForwards() {
        synchronized(forwardLock) { forwardsStopped = true }
        localForwarders.keys
            .forEach { id -> localForwarders.remove(id)?.let { runCatching { it.close() } } }
        remoteForwards.keys.forEach { id ->
            remoteForwards.remove(id)
                ?.let { forward -> runCatching { ssh.remotePortForwarder.cancel(forward) } }
        }
        dynamicForwarders.keys
            .forEach { id -> dynamicForwarders.remove(id)?.let { runCatching { it.close() } } }
    }

    /**
     * Reuses this connection's already-authenticated [ssh]: no second connection, no re-auth, no
     * separate credential path, and it works unchanged through a ProxyJump chain, an SFTP channel being
     * just another channel over the same transport.
     *
     * sshj's real transfer clients only, never a shell/`cat` hack. SFTP is preferred, with SCP as the
     * fallback when the server has no SFTP subsystem (SSHClient.newSFTPClient throwing is the only
     * signal sshj gives for that). Both implement [FileTransfer], so one code path serves either.
     */
    private fun openFileTransfer(): Pair<FileTransfer, Closeable?> =
        try {
            val sftp = ssh.newSFTPClient()
            sftp.fileTransfer to sftp
        } catch (e: IOException) {
            Log.i(LOG_TAG, "SFTP unavailable (${e.message}), falling back to SCP")
            ssh.newSCPFileTransfer() to null
        }

    /**
     * Only answerable via SFTP's `stat`, so an unavailable subsystem is `Result.failure` and not a
     * guessed `false`: a caller must never mistake "couldn't check" for "doesn't exist" and clobber
     * something it never looked at.
     */
    suspend fun remoteFileExists(remotePath: String): Result<Boolean> =
        withContext(Dispatchers.IO) {
            try {
                ssh.newSFTPClient()
                    .use { sftp -> Result.success(sftp.statExistence(remotePath) != null) }
            } catch (e: IOException) {
                Result.failure(e)
            } catch (e: IllegalStateException) {
                // sshj throws this, not an IOException, when the transport has already dropped.
                Result.failure(e)
            }
        }

    /**
     * SFTP-only, and [Result.failure] is a real outcome: SCP has no listing operation, so the caller
     * degrades to a typed path and says so instead of showing an empty directory, which would claim
     * something different.
     *
     * A short-lived client per listing, like [remoteFileExists]: [cancelActiveTransfer] closes
     * [activeTransfer] out from under its user, so a shared client would let an unrelated cancelled
     * transfer kill a listing.
     *
     * SFTP has no tilde expansion, so a typed `~/logs` becomes `./logs` for `canonicalize`, which runs
     * before `ls` so [RemoteListing.path] is absolute and breadcrumb arithmetic works on a real path.
     * Symlinks are followed, since `ls` reports the link's own type and a symlinked directory would
     * otherwise list as an untappable file.
     */
    suspend fun listRemoteDirectory(remotePath: String): Result<RemoteListing> =
        withContext(Dispatchers.IO) {
            try {
                ssh.newSFTPClient().use { sftp ->
                    val resolved = sftp.canonicalize(expandTildeForSftp(remotePath))
                    val entries =
                        sftp.ls(resolved).map { info ->
                            RemoteEntry(
                                name = info.name,
                                path = info.path,
                                isDirectory = info.isDirectory || (info.attributes.type == FileMode.Type.SYMLINK && runCatching {
                                    sftp.stat(
                                        info.path
                                    ).type == FileMode.Type.DIRECTORY
                                }.getOrDefault(false)),
                                size = info.attributes.size.takeIf { info.attributes.has(FileAttributes.Flag.SIZE) }
                                    ?: -1L,
                                mtime = info.attributes.mtime.takeIf { info.attributes.has(FileAttributes.Flag.ACMODTIME) }
                                    ?: -1L,
                            )
                        }
                    Result.success(RemoteListing(resolved, entries))
                }
            } catch (e: IOException) {
                Result.failure(e)
            } catch (e: IllegalStateException) {
                Result.failure(e)
            }
        }

    /**
     * Reusing the live connection means no second authentication (so a run still works after a windowed
     * biometric credential's window has closed), no second host-key decision, and no ambiguity about
     * which machine answered, which a fresh dial to a load-balanced address cannot promise. Nothing
     * here can accept a host key, because nothing here verifies one.
     *
     * It is not the session's shell, though. An `exec` channel starts clean: no working directory, no
     * shell variables, no tmux context. That is the difference from SEND_TO_CURRENT, which types into
     * the live shell and inherits all of it, and the picker says so per row.
     *
     * [command] runs verbatim, so it arrives substituted and quoted.
     *
     * If the session forwards an agent, this exec channel gets no `SSH_AUTH_SOCK`, but the socket the
     * shell's session created is still on the remote host and readable by the same user.
     */
    suspend fun execCapture(command: String): CaptureResult =
        withContext(Dispatchers.IO) {
            try {
                withTimeoutOrNull(CAPTURE_TIMEOUT_MS) {
                    execAndCollect(ssh, command)
                } ?: CaptureResult(
                    "",
                    "",
                    false,
                    false,
                    null,
                    error = "Timed out after ${CAPTURE_TIMEOUT_MS / 1000}s"
                )
            } catch (e: Exception) {
                // Most likely the session dropped between the menu tap and this call. Report it
                // like every other capture failure; the caller has a result sheet to fill either
                // way.
                CaptureResult(
                    "",
                    "",
                    false,
                    false,
                    null,
                    error = e.message ?: "Could not run the script on this session"
                )
            }
        }

    /**
     * [destination] is a SAF document `Uri` the caller already holds write access to. Cancellable via
     * [cancelActiveTransfer], best-effort on the SCP fallback path.
     *
     * [onProgress] fires from this IO thread with sshj's cumulative byte count and the remote size,
     * which comes free from the `stat` sshj already does before copying a byte.
     *
     * That size is compared against the final progress report, and a short transfer is Result.failure
     * instead of a silently accepted partial file. "No exception thrown" is not treated as proof.
     */
    suspend fun downloadFile(
        remotePath: String,
        destination: Uri,
        onProgress: (bytesTransferred: Long, totalBytes: Long) -> Unit
    ): Result<Long> =
        withContext(Dispatchers.IO) {
            var lastReported = 0L
            var expectedSize = -1L
            val listener =
                fileTransferListener { transferred, total ->
                    lastReported = transferred
                    expectedSize = total
                    onProgress(transferred, total)
                }
            try {
                val (xfer, closeable) = openFileTransfer()
                activeTransfer = closeable
                try {
                    // A cancel while the channel was opening found nothing to close.
                    ensureActive()
                    xfer.transferListener = listener
                    xfer.download(remotePath, UriDestFile(context, destination))
                } finally {
                    runCatching { closeable?.close() }
                    if (activeTransfer === closeable) activeTransfer = null
                }
                if (expectedSize >= 0 && lastReported != expectedSize) {
                    Result.failure(IOException("Downloaded $lastReported bytes but the remote file is $expectedSize bytes - the transfer looks incomplete"))
                } else {
                    Result.success(lastReported)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Broad, beyond IOException: sshj reports a dropped transport with an
                // IllegalStateException.
                Result.failure(e)
            }
        }

    /**
     * Verification runs the other way round from [downloadFile]: there is no upfront remote size to
     * check against, the destination not existing yet, so this re-`stat`s [remotePath] afterwards and
     * compares it to [source]'s length. A mismatch, "couldn't re-stat" included, is a failure.
     *
     * No opinion on overwrite. The caller resolves that via [remoteFileExists] and a confirmation
     * dialog before ever getting here.
     */
    suspend fun uploadFile(
        remotePath: String,
        source: Uri,
        onProgress: (bytesTransferred: Long, totalBytes: Long) -> Unit
    ): Result<Long> =
        withContext(Dispatchers.IO) {
            var lastReported = 0L
            val listener = fileTransferListener { transferred, total ->
                lastReported = transferred; onProgress(
                transferred,
                total
            )
            }
            try {
                val localSource = UriSourceFile(context, source)
                val expectedSize = localSource.length
                val (xfer, closeable) = openFileTransfer()
                activeTransfer = closeable
                try {
                    ensureActive()
                    xfer.transferListener = listener
                    // Otherwise sshj follows up with a chmod to the source's 0644, existing files included.
                    (xfer as? SFTPFileTransfer)?.preserveAttributes = false
                    xfer.upload(localSource, remotePath)
                } finally {
                    runCatching { closeable?.close() }
                    if (activeTransfer === closeable) activeTransfer = null
                }
                val remoteSize =
                    try {
                        ssh.newSFTPClient().use { it.stat(remotePath).size }
                    } catch (e: IOException) {
                        null
                    }
                val problem = uploadVerificationError(remoteSize, expectedSize)
                if (problem != null) Result.failure(IOException(problem)) else Result.success(lastReported)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

    suspend fun readRemoteText(path: String): Result<RemoteText> =
        withContext(Dispatchers.IO) {
            try {
                ssh.newSFTPClient().use { sftp ->
                    val attrs = sftp.stat(path)
                    // Anything but a regular file: a directory, but also /dev/zero or a FIFO, whose
                    // stat size is 0 and whose read never ends.
                    if (attrs.type != FileMode.Type.REGULAR) throw RemoteFileNotText("this isn't a regular file")
                    if (attrs.size > MAX_REMOTE_TEXT_BYTES) throw RemoteFileNotText("the file is larger than 2 MiB")
                    val bytes =
                        sftp.open(path).use { file ->
                            file.ReadAheadRemoteFileInputStream(16).use { readAtMost(it, MAX_REMOTE_TEXT_BYTES) }
                        }
                    Result.success(RemoteTextCodec.decode(bytes, attrs.mtime))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                Result.failure(e)
            } catch (e: IllegalStateException) {
                Result.failure(e)
            }
        }

    /**
     * Writes through the path in place (`TRUNC`, not temp-and-rename) so mode, owner, hard links and a
     * symlink all survive. The cost is that a connection drop mid-write leaves a truncated file, which
     * is why the editor keeps the buffer and leaves Save enabled on failure.
     *
     * [expectedMtime] of -1 skips the conflict check.
     */
    suspend fun writeRemoteText(path: String, bytes: ByteArray, expectedMtime: Long): Result<Long> =
        withContext(Dispatchers.IO) {
            try {
                ssh.newSFTPClient().use { sftp ->
                    if (expectedMtime != -1L) {
                        val before = sftp.stat(path).mtime
                        if (before != expectedMtime) return@use Result.failure(RemoteFileChanged(before))
                    }
                    sftp.open(path, EnumSet.of(OpenMode.WRITE, OpenMode.CREAT, OpenMode.TRUNC)).use { file ->
                        // One write() call is one SFTP packet, and OpenSSH drops the connection on
                        // anything over 256 KiB - after TRUNC has already emptied the file.
                        file.RemoteFileOutputStream(0L, 16).use { bytes.inputStream().copyTo(it, 32 * 1024) }
                    }
                    val after = sftp.stat(path)
                    if (after.size != bytes.size.toLong()) {
                        Result.failure(IOException("Saved, but the server now reports ${after.size} bytes for a ${bytes.size}-byte file - the write looks incomplete"))
                    } else {
                        Result.success(after.mtime)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                Result.failure(e)
            } catch (e: IllegalStateException) {
                Result.failure(e)
            }
        }

    /** The stat size is advisory: the file can grow between stat and read. */
    private fun readAtMost(input: InputStream, limit: Long): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(32 * 1024)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) return out.toByteArray()
            if (out.size() + n > limit) throw RemoteFileNotText("the file is larger than 2 MiB")
            out.write(buffer, 0, n)
        }
    }

    /**
     * Closes [activeTransfer], the SFTP client actually doing the copy, which aborts its blocked
     * read/write and unwinds the suspended call as a failure the caller recognises. A no-op on the SCP
     * fallback path, where sshj gives no handle to interrupt early; cancelling the calling coroutine
     * is what stops that one.
     */
    fun cancelActiveTransfer() {
        val transfer = activeTransfer ?: return
        // Off the main thread: a socket write refused there has already advanced sshj's cipher state,
        // which costs the whole session.
        scope.launch(Dispatchers.IO) { runCatching { transfer.close() } }
    }

    /**
     * SFTP-only, like [listRemoteDirectory]: there is no rename over SCP to fall back to. Pass
     * [overwrite] only once the user has confirmed replacing [toPath].
     */
    suspend fun renameRemote(fromPath: String, toPath: String, overwrite: Boolean = false): Result<Unit> =
        withContext(Dispatchers.IO) {
            try {
                val flags =
                    if (overwrite) EnumSet.of(RenameFlags.OVERWRITE) else EnumSet.noneOf(RenameFlags::class.java)
                ssh.newSFTPClient().use { it.rename(fromPath, toPath, flags) }
                Result.success(Unit)
            } catch (e: IOException) {
                Result.failure(e)
            } catch (e: IllegalStateException) {
                Result.failure(e)
            }
        }

    /** A directory here fails with the server's own error rather than silently doing nothing. */
    suspend fun removeRemoteFile(path: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            try {
                ssh.newSFTPClient().use { it.rm(path) }
                Result.success(Unit)
            } catch (e: IOException) {
                Result.failure(e)
            } catch (e: IllegalStateException) {
                Result.failure(e)
            }
        }

    /** SFTP's `rmdir` refuses a non-empty directory; that refusal surfaces as-is rather than recursing. */
    suspend fun removeRemoteDir(path: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            try {
                ssh.newSFTPClient().use { it.rmdir(path) }
                Result.success(Unit)
            } catch (e: IOException) {
                Result.failure(e)
            } catch (e: IllegalStateException) {
                Result.failure(e)
            }
        }

    suspend fun makeRemoteDir(path: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            try {
                ssh.newSFTPClient().use { it.mkdir(path) }
                Result.success(Unit)
            } catch (e: IOException) {
                Result.failure(e)
            } catch (e: IllegalStateException) {
                Result.failure(e)
            }
        }
}

/**
 * Fails `accept` on a closed socket with a plain `IOException`. sshj's accept loop swallows the
 * `SocketException` and spins unless its thread was also interrupted.
 */
internal class ForwardServerSocket : ServerSocket() {
    override fun accept(): Socket =
        try {
            super.accept()
        } catch (e: SocketException) {
            if (isClosed) throw IOException("Listener closed", e) else throw e
        }
}

/**
 * Runs [listen] until [serverSocket] is closed. sshj ends its loop when opening the channel for any
 * one client fails, a refused target included, so it is restarted while the transport is up.
 */
internal fun serveForward(serverSocket: ServerSocket, transportUp: () -> Boolean, listen: () -> Unit) {
    while (true) {
        try {
            listen()
            return
        } catch (e: IOException) {
            if (serverSocket.isClosed) return
            if (!transportUp()) throw e
            Log.i(LOG_TAG, "forwarded connection failed: ${e.message}")
            // accept() failing for good, out of file descriptors say, must not spin.
            Thread.sleep(100)
        }
    }
}

/**
 * Single-file only, so `TransferListener.directory` just recurses into itself. Throwing from the
 * listener is what stops a copy that has nothing to close, SCP's among them.
 */
internal fun CoroutineScope.fileTransferListener(
    onProgress: (bytesTransferred: Long, totalBytes: Long) -> Unit
): TransferListener =
    object : TransferListener {
        override fun directory(name: String): TransferListener = this

        override fun file(name: String, size: Long): StreamCopier.Listener =
            StreamCopier.Listener { transferred ->
                ensureActive()
                onProgress(transferred, size)
            }
    }

/** Closing a listener can leave its loop in a channel open for seconds, by when a restart may own [id]. */
internal fun <T : Any> Map<Long, T>.superseded(id: Long, owner: T): Boolean = get(id).let { it != null && it !== owner }

// A banner is a notice the server sends before login, so it gets no say over the terminal:
// without the filter it could set the title or write the clipboard through OSC 52.
internal fun bannerForTerminal(banner: String): String {
    val text = banner.replace("\r\n", "\n").replace('\r', '\n')
        .filter { it == '\n' || it == '\t' || !it.isISOControl() }
    if (text.isBlank()) return ""
    return text.removeSuffix("\n").replace("\n", "\r\n") + "\r\n"
}
