package io.github.lordofpolls.shellwave.ssh

import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.SharedPreferences
import com.termux.terminal.TerminalEmulator
import com.termux.terminal.TerminalOutput
import com.termux.terminal.TerminalSessionClient
import io.github.lordofpolls.shellwave.core.db.dao.ColorSchemeDao
import io.github.lordofpolls.shellwave.core.db.dao.HostDao
import io.github.lordofpolls.shellwave.core.db.dao.PortForwardDao
import io.github.lordofpolls.shellwave.core.db.dao.TerminalProfileDao
import io.github.lordofpolls.shellwave.core.db.entities.ColorSchemeEntity
import io.github.lordofpolls.shellwave.core.db.entities.HostEntity
import io.github.lordofpolls.shellwave.core.db.entities.PortForwardEntity
import io.github.lordofpolls.shellwave.core.db.entities.TerminalProfileEntity
import io.github.lordofpolls.shellwave.core.prefs.FakeSharedPreferences
import io.github.lordofpolls.shellwave.service.SessionAlerts
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import net.schmizz.sshj.common.DisconnectReason
import net.schmizz.sshj.transport.TransportException
import net.schmizz.sshj.transport.verification.HostKeyVerifier
import net.schmizz.sshj.userauth.UserAuthException
import net.schmizz.sshj.userauth.method.ChallengeResponseProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.security.KeyPairGenerator
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * Just enough of [Context] for SessionManager's own code path: a working prefs store (used by
 * SupportPreferences/AppearancePreferences), a [filesDir] for the known_hosts file, and inert
 * foreground-service starts. Everything else on the real [ContextWrapper] delegates to a `null`
 * base and would NPE if this test ever exercised it.
 */
private class FakeContext(private val tempDir: File) : ContextWrapper(null) {
    private val prefs = FakeSharedPreferences()
    override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences = prefs
    override fun getFilesDir(): File = tempDir
    override fun getApplicationContext(): Context = this
    override fun startForegroundService(service: Intent): ComponentName? = null
    override fun startService(service: Intent): ComponentName? = null
}

/**
 * A no-op stand-in for the real [SessionAlerts]: the real one posts through `Dispatchers.Main`,
 * which has no working implementation on the plain JVM this test runs on (no Robolectric, no
 * kotlinx-coroutines-test in this project - see SessionAlerts.kt's `open` markers).
 */
private class NoopSessionAlerts(
    context: Context,
    val notices: MutableList<String> = mutableListOf(),
    val events: MutableList<String> = mutableListOf(),
) : SessionAlerts(context) {
    override fun dropped(sessionId: Long, label: String) {
        events += "dropped"
    }
    override fun stopped(sessionId: Long, label: String, reason: String) {
        events += "stopped: $reason"
    }
    var onReconnected: () -> Unit = {}
    override fun reconnected(sessionId: Long, label: String) {
        events += "reconnected"
        onReconnected()
    }
    override fun forget(sessionId: Long) {
        events += "forget"
    }
    override fun notice(sessionId: Long, label: String, message: String) {
        notices += message
    }
}

private class EmptyHostDao : HostDao {
    val countConnectCalls = AtomicInteger(0)
    val touchCalls = AtomicInteger(0)

    @Volatile
    var allowLegacy = false

    @Volatile
    var deleted = false

    override fun observeAll(): Flow<List<HostEntity>> = TODO("not used")
    override fun observeRecents(limit: Int): Flow<List<HostEntity>> = TODO("not used")
    override suspend fun getById(id: Long): HostEntity? = if (deleted) null else HostEntity(
        id = id,
        label = null,
        hostname = "example.invalid",
        port = 22,
        username = "user",
        credentialId = 1L,
        lastConnectedAt = null,
        createdAt = 0L,
        allowLegacyAlgorithms = allowLegacy,
    )
    override suspend fun insert(host: HostEntity): Long = TODO("not used")
    override suspend fun update(host: HostEntity) = TODO("not used")
    override suspend fun delete(host: HostEntity) = TODO("not used")
    override suspend fun getProxyJumpDependents(hostId: Long): List<HostEntity> = TODO("not used")

    override suspend fun countHostsUsingCredential(credentialId: Long): Int = TODO("not used")

    override suspend fun deleteUnusedTerminalProfile(id: Long) = TODO()
    override suspend fun deleteUnusedColorScheme(id: Long) = TODO()
    override suspend fun touchLastConnected(id: Long, timestamp: Long) {
        touchCalls.incrementAndGet()
    }

    override suspend fun countConnect(id: Long) {
        countConnectCalls.incrementAndGet()
    }

    override suspend fun clearGroup(groupId: Long) = TODO()

    override suspend fun setPosition(id: Long, position: Int) = TODO()
}

private class FakeTerminalProfileDao(private val onGetDefault: () -> Unit = {}) : TerminalProfileDao {
    override suspend fun getAll(): List<TerminalProfileEntity> = TODO("not used")
    override suspend fun getDefault(): TerminalProfileEntity? {
        onGetDefault()
        return null // falls back to DEFAULT_TERMINAL_PROFILE
    }
    override fun observeDefault(): Flow<TerminalProfileEntity?> = TODO("not used")
    override suspend fun getById(id: Long): TerminalProfileEntity? = TODO("not used")
    override suspend fun insert(profile: TerminalProfileEntity): Long = TODO("not used")
    override suspend fun update(profile: TerminalProfileEntity) = TODO("not used")
    override suspend fun delete(profile: TerminalProfileEntity) = TODO("not used")
    override suspend fun hostIdsUsing(profileId: Long): List<Long> = TODO("not used")
    override suspend fun setHostProfile(hostId: Long, profileId: Long) = TODO("not used")
}

private class FakeColorSchemeDao : ColorSchemeDao {
    override suspend fun getAll(): List<ColorSchemeEntity> = TODO("not used")
    override suspend fun getDefault(): ColorSchemeEntity? = null // falls back to DEFAULT_COLOR_SCHEME
    override fun observeDefault(): Flow<ColorSchemeEntity?> = TODO("not used")
    override suspend fun getById(id: Long): ColorSchemeEntity? = TODO("not used")
    override suspend fun insert(scheme: ColorSchemeEntity): Long = TODO("not used")
    override suspend fun update(scheme: ColorSchemeEntity) = TODO("not used")
    override suspend fun delete(scheme: ColorSchemeEntity) = TODO("not used")
    override suspend fun hostIdsUsing(schemeId: Long): List<Long> = TODO("not used")
    override suspend fun setHostScheme(hostId: Long, schemeId: Long) = TODO("not used")
}

private class FakePortForwardDao : PortForwardDao {
    val hostQueries = AtomicInteger(0)
    var forwards = emptyList<PortForwardEntity>()
    override suspend fun getForHost(hostId: Long): List<PortForwardEntity> {
        hostQueries.incrementAndGet()
        return forwards
    }
    override fun observeForHost(hostId: Long): Flow<List<PortForwardEntity>> = TODO("not used")
    override suspend fun insert(forward: PortForwardEntity): Long = TODO("not used")
    override suspend fun update(forward: PortForwardEntity) = TODO("not used")
    override suspend fun delete(forward: PortForwardEntity) = TODO("not used")
}

/**
 * A fake [SshConnection] whose [connect] suspends on [connectGate] instead of touching a real
 * socket - see SshConnection.kt's `open` markers, added for exactly this.
 */
private class FakeSshConnection(
    scope: CoroutineScope,
    context: Context,
    onDisconnected: (Boolean) -> Unit = {},
) : SshConnection(scope, context, onDisconnected) {
    val connectGate = CompletableDeferred<Unit>()

    @Volatile
    var connectError: Throwable? = null

    @Volatile
    var disconnectCalls = 0

    @Volatile
    var stopAllForwardsCalls = 0

    /**
     * Set the instant [connect] is actually reached and about to suspend on [connectGate] - unlike
     * SessionSummary.status, which is already CONNECTING the moment `openSession` creates the entry,
     * before the async `attemptConnect()` coroutine has even been scheduled. Tests poll this, not
     * `status`, to know the fake connection attempt is genuinely in flight.
     */
    @Volatile
    var connectStarted = false

    @Volatile
    var agentKeysSeen: List<AgentKey>? = null

    @Volatile
    var dialled: String? = null

    @Volatile
    var allowLegacySeen: Boolean? = null

    @Volatile
    var resilientSlotSeen: Int? = null

    val forwardsStarted = CopyOnWriteArrayList<Long>()

    override suspend fun startLocalForward(
        forwardId: Long,
        bindAddress: String,
        bindPort: Int,
        targetHost: String,
        targetPort: Int,
    ): Result<Unit> {
        forwardsStarted += forwardId
        return Result.success(Unit)
    }

    @Volatile
    var hopsSeen: List<ProxyHop> = emptyList()

    @Volatile
    var progressSink: ((Int, ConnectStep) -> Unit)? = null

    /** Stands in for the emulator a real connect() builds; the field has a private setter. */
    @Volatile
    var emulatorOnConnect: TerminalEmulator? = null

    override suspend fun connect(
        host: String,
        port: Int,
        username: String,
        authMethod: AuthMethod,
        hostKeyVerifier: HostKeyVerifier,
        cols: Int,
        rows: Int,
        resilientSlot: Int?,
        cursorStyle: Int?,
        cursorBlink: Boolean,
        transcriptRows: Int?,
        hops: List<ProxyHop>,
        agentKeys: List<AgentKey>,
        allowLegacyAlgorithms: Boolean,
        onProgress: (Int, ConnectStep) -> Unit,
    ) {
        progressSink = onProgress
        resilientSlotSeen = resilientSlot
        agentKeysSeen = agentKeys
        allowLegacySeen = allowLegacyAlgorithms
        hopsSeen = hops
        dialled = "$host:$port"
        connectStarted = true
        connectGate.await()
        connectError?.let { throw it }
        emulatorOnConnect?.let {
            SshConnection::class.java.getDeclaredField("emulator").apply { isAccessible = true }.set(this, it)
        }
    }

    override fun disconnect() {
        disconnectCalls++
    }

    @Volatile
    var onStopAllForwards: () -> Unit = {}

    override fun stopAllForwards() {
        onStopAllForwards()
        stopAllForwardsCalls++
    }
}

class SessionManagerTest {

    private fun fakeConnections(manager: SessionManager, tempDir: File): List<FakeSshConnection> {
        val connections = CopyOnWriteArrayList<FakeSshConnection>()
        manager.connectionFactory = { _ ->
            FakeSshConnection(CoroutineScope(SupervisorJob() + Dispatchers.Default), FakeContext(tempDir))
                .also { connections += it }
        }
        return connections
    }

    @Test
    fun localNetwork_isAskedForByTheUsersAttemptAndNeverByAnAutomaticRetry() {
        val tempDir = createTempDir()
        val manager = newManager(tempDir)
        val connections = fakeConnections(manager, tempDir)
        val asked = CopyOnWriteArrayList<String>()
        manager.askForNetwork = { asked += it }

        val id = manager.openSession(spec())
        manager.beginConnectIfNeeded(id, 80, 24, 8, 16)
        waitUntil(message = "no connect()") { connections.size == 1 && connections[0].connectStarted }
        connections[0].connectGate.complete(Unit)
        waitUntil(message = "not CONNECTED") { summaryOf(manager, id).status == SessionStatus.CONNECTED }
        handleDisconnected(manager, id, clean = false)
        manager.reconnectNow(id) // cuts the backoff short; the attempt is still the loop's
        waitUntil(message = "no retry") { connections.size == 2 && connections[1].connectStarted }

        assertEquals(listOf("example.invalid"), asked.toList())
        manager.closeSession(id)
    }

    @Test
    fun localNetwork_aTabClosedWhileThePromptIsUpDoesNotConnect() {
        val tempDir = createTempDir()
        val manager = newManager(tempDir)
        val connections = fakeConnections(manager, tempDir)
        val asking = CompletableDeferred<Unit>()
        val answer = CompletableDeferred<Unit>()
        val returned = CompletableDeferred<Unit>()
        manager.askForNetwork = {
            asking.complete(Unit)
            answer.await()
            returned.complete(Unit)
        }

        val id = manager.openSession(spec())
        manager.beginConnectIfNeeded(id, 80, 24, 8, 16)
        runBlocking { withTimeout(5_000) { asking.await() } }
        manager.closeSession(id)
        answer.complete(Unit)
        runBlocking { withTimeout(5_000) { returned.await() } }
        Thread.sleep(100) // nothing to wait on: the point is that no connect() follows

        assertFalse(connections.single().connectStarted)
    }

    @Test
    fun localNetwork_isLookedUpOnlyForAFailureItCouldExplain() {
        val tempDir = createTempDir()
        val manager = newManager(tempDir)
        val connections = fakeConnections(manager, tempDir)
        val lookups = AtomicInteger()
        manager.networkBlocked = {
            lookups.incrementAndGet()
            true
        }

        fun fail(error: Exception): SessionSummary {
            val id = manager.openSession(spec())
            manager.beginConnectIfNeeded(id, 80, 24, 8, 16)
            val connection = connections.last()
            connection.connectError = error
            connection.connectGate.complete(Unit)
            waitUntil(message = "not FAILED") { summaryOf(manager, id).status == SessionStatus.FAILED }
            return summaryOf(manager, id)
        }

        fail(UserAuthException("Exhausted available authentication methods"))
        assertEquals(0, lookups.get())

        val blocked = fail(java.net.SocketTimeoutException("connect timed out"))
        assertEquals(1, lookups.get())
        assertTrue(blocked.failure!!.localNetworkBlocked)
        assertEquals(blocked.failure!!.body, blocked.error)
    }

    private val notices = CopyOnWriteArrayList<String>()
    private val alerts = CopyOnWriteArrayList<String>()

    private fun newManager(
        tempDir: File,
        hostDao: EmptyHostDao = EmptyHostDao(),
        onReconnected: () -> Unit = {},
        portForwardDao: FakePortForwardDao = FakePortForwardDao(),
        gate: KeyboardInteractiveGate = KeyboardInteractiveGate(),
        terminalProfileDao: TerminalProfileDao = FakeTerminalProfileDao(),
        context: Context = FakeContext(tempDir),
    ): SessionManager {
        return SessionManager(
            context,
            hostDao,
            terminalProfileDao,
            FakeColorSchemeDao(),
            portForwardDao,
            HostVerificationGate(),
            gate,
            NoopSessionAlerts(context, notices, alerts).also { it.onReconnected = onReconnected },
        )
    }

    private fun spec() = ConnectionSpec(
        hostname = "example.invalid",
        port = 22,
        username = "user",
        authMethod = AuthMethod.Password("hunter2"),
        hostId = null,
    )

    private fun summaryOf(manager: SessionManager, id: Long): SessionSummary =
        manager.summaries.value.first { it.id == id }

    private fun waitUntil(timeoutMs: Long = 5_000, message: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!condition()) {
            check(System.currentTimeMillis() < deadline) { message }
            Thread.sleep(1)
        }
    }

    private fun handleDisconnected(manager: SessionManager, id: Long, clean: Boolean) {
        SessionManager::class.java.getDeclaredMethod(
            "handleDisconnected",
            Long::class.javaPrimitiveType,
            Boolean::class.javaPrimitiveType,
        ).apply { isAccessible = true }.invoke(manager, id, clean)
    }

    /** What connect() was told for the target and for the jump host, first connect then reconnect. */
    private fun legacyFlagsAcrossReconnect(
        stored: Boolean,
        onHost: Boolean,
        betweenConnects: (EmptyHostDao) -> Unit,
    ): List<Pair<Boolean?, Boolean>> {
        val tempDir = createTempDir()
        val hostDao = EmptyHostDao().apply { allowLegacy = onHost }
        val manager = newManager(tempDir, hostDao = hostDao)
        val connections = CopyOnWriteArrayList<FakeSshConnection>()
        manager.connectionFactory = { _ ->
            FakeSshConnection(CoroutineScope(SupervisorJob() + Dispatchers.Default), FakeContext(tempDir))
                .also { connections += it }
        }
        val hop = ProxyHop("jump", 22, "u", AuthMethod.Password("p"), hostId = 2, allowLegacyAlgorithms = stored)
        val id = manager.openSession(spec().copy(hostId = 1, proxyHops = listOf(hop), allowLegacyAlgorithms = stored))

        fun connect(index: Int): Pair<Boolean?, Boolean> {
            waitUntil(message = "timed out waiting for connect() #$index") {
                connections.size > index && connections[index].connectStarted
            }
            val seen = connections[index].allowLegacySeen to connections[index].hopsSeen.single().allowLegacyAlgorithms
            connections[index].connectGate.complete(Unit)
            waitUntil(message = "timed out waiting for CONNECTED") { summaryOf(manager, id).status == SessionStatus.CONNECTED }
            return seen
        }

        manager.beginConnectIfNeeded(id, 80, 24, 8, 16)
        val first = connect(0)
        betweenConnects(hostDao)
        handleDisconnected(manager, id, clean = true)
        manager.reconnectNow(id)
        return listOf(first, connect(1))
    }

    @Test
    fun reconnect_readsTheHostsLegacySwitchAgain() {
        assertEquals(
            listOf(false to false, true to true),
            legacyFlagsAcrossReconnect(stored = false, onHost = false) { it.allowLegacy = true },
        )
    }

    @Test
    fun reconnect_keepsTheStoredLegacySwitchWhenTheHostIsDeleted() {
        assertEquals(
            listOf(false to false, true to true),
            legacyFlagsAcrossReconnect(stored = true, onHost = false) { it.deleted = true },
        )
    }

    @Test
    fun agentKeys_surviveADropAndFailedRetriesButNotAFailedFirstConnect() {
        val tempDir = createTempDir()
        val manager = newManager(tempDir)
        val connections = CopyOnWriteArrayList<FakeSshConnection>()
        manager.connectionFactory = { _ ->
            FakeSshConnection(
                CoroutineScope(SupervisorJob() + Dispatchers.Default),
                FakeContext(tempDir),
            ).also { connections += it }
        }
        val pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
        val keys = listOf(AgentKey(pair.private, pair.public, "laptop"))

        fun awaitConnect(index: Int) =
            waitUntil(message = "timed out waiting for connect() #$index") {
                connections.size > index && connections[index].connectStarted
            }

        fun failConnect(index: Int, id: Long) {
            connections[index].connectError = java.io.IOException("boom")
            connections[index].connectGate.complete(Unit)
            waitUntil(message = "timed out waiting for FAILED") { summaryOf(manager, id).status == SessionStatus.FAILED }
        }

        val keptId = manager.openSession(spec(), keys)
        manager.beginConnectIfNeeded(keptId, 80, 24, 8, 16)
        awaitConnect(0)
        assertEquals(1, connections[0].agentKeysSeen?.size)
        connections[0].connectGate.complete(Unit)
        waitUntil(message = "timed out waiting for CONNECTED") { summaryOf(manager, keptId).status == SessionStatus.CONNECTED }
        handleDisconnected(manager, keptId, clean = true)

        manager.reconnectNow(keptId)
        awaitConnect(1)
        assertEquals(1, connections[1].agentKeysSeen?.size)
        failConnect(1, keptId)
        assertFalse(summaryOf(manager, keptId).error!!.contains(AGENT_OFF_FOR_TAB))
        manager.reconnectNow(keptId)
        awaitConnect(2)
        assertEquals(1, connections[2].agentKeysSeen?.size)
        assertTrue(notices.isEmpty())

        val failedId = manager.openSession(spec(), keys)
        manager.beginConnectIfNeeded(failedId, 80, 24, 8, 16)
        awaitConnect(3)
        failConnect(3, failedId)
        assertTrue(summaryOf(manager, failedId).error!!.contains(AGENT_OFF_FOR_TAB))
        manager.reconnectNow(failedId)
        awaitConnect(4)
        assertEquals(0, connections[4].agentKeysSeen?.size)
        assertTrue(notices.isEmpty())
    }

    private class Forwarding(val manager: SessionManager, val id: Long, val connection: FakeSshConnection)

    private fun openForwarding(keys: List<AgentKey>, beforeConnected: (SessionManager, Long) -> Unit = { _, _ -> }): Forwarding {
        val tempDir = createTempDir()
        val manager = newManager(tempDir)
        var fake: FakeSshConnection? = null
        manager.connectionFactory = { _ ->
            FakeSshConnection(CoroutineScope(SupervisorJob() + Dispatchers.Default), FakeContext(tempDir)).also { fake = it }
        }
        val id = manager.openSession(spec(), keys)
        manager.beginConnectIfNeeded(id, 80, 24, 8, 16)
        waitUntil(message = "timed out waiting for connect()") { fake?.connectStarted == true }
        beforeConnected(manager, id)
        fake!!.connectGate.complete(Unit)
        waitUntil(message = "timed out waiting for CONNECTED") { summaryOf(manager, id).status == SessionStatus.CONNECTED }
        return Forwarding(manager, id, fake!!)
    }

    private fun oneKey(): List<AgentKey> {
        val pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
        return listOf(AgentKey(pair.private, pair.public, "laptop"))
    }

    @Test
    fun agentMarker_showsOnlyForAConnectedSessionThatIsReallyForwarding() {
        val live = openForwarding(oneKey())
        assertTrue(summaryOf(live.manager, live.id).agentForwarding)

        handleDisconnected(live.manager, live.id, clean = true)
        assertFalse(summaryOf(live.manager, live.id).agentForwarding)
    }

    @Test
    fun agentMarker_returnsWhenAReconnectIsNotRefused() {
        val tempDir = createTempDir()
        val manager = newManager(tempDir)
        val connections = CopyOnWriteArrayList<FakeSshConnection>()
        manager.connectionFactory = { _ ->
            FakeSshConnection(CoroutineScope(SupervisorJob() + Dispatchers.Default), FakeContext(tempDir))
                .also { connections += it }
        }
        val id = manager.openSession(spec(), oneKey())

        fun connect(index: Int, refuse: Boolean) {
            waitUntil(message = "timed out waiting for connect() #$index") {
                connections.size > index && connections[index].connectStarted
            }
            if (refuse) manager.handleAgentForwardingRefused(id)
            connections[index].connectGate.complete(Unit)
            waitUntil(message = "timed out waiting for CONNECTED") { summaryOf(manager, id).status == SessionStatus.CONNECTED }
        }

        manager.beginConnectIfNeeded(id, 80, 24, 8, 16)
        connect(0, refuse = true)
        assertFalse(summaryOf(manager, id).agentForwarding)
        handleDisconnected(manager, id, clean = true)
        manager.reconnectNow(id)
        connect(1, refuse = false)
        assertTrue(summaryOf(manager, id).agentForwarding)
    }

    @Test
    fun agentMarker_isAbsentWhenTheServerRefusedOrThereAreNoKeys() {
        val refused = openForwarding(oneKey()) { manager, id -> manager.handleAgentForwardingRefused(id) }
        assertFalse(summaryOf(refused.manager, refused.id).agentForwarding)

        val none = openForwarding(emptyList())
        assertFalse(summaryOf(none.manager, none.id).agentForwarding)
    }

    @Test
    fun agentForwardingRefusalIsNoticedOncePerSession() {
        val tempDir = createTempDir()
        val manager = newManager(tempDir)
        manager.connectionFactory = { _ ->
            FakeSshConnection(CoroutineScope(SupervisorJob() + Dispatchers.Default), FakeContext(tempDir))
        }
        val id = manager.openSession(spec())
        repeat(2) { manager.handleAgentForwardingRefused(id) }
        assertEquals(1, notices.size)
    }

    /**
     * `handleDisconnected` fires while `attemptConnect` is still suspended inside `connect()` - a
     * shell that ends (or a socket that drops) in the window between `connect()` starting its reader
     * coroutine and the CONNECTED promotion, per attemptConnect's own comment. The stale attempt must
     * not win the race and report a session that in fact just went RECONNECTING.
     */
    @Test
    fun generationGuard_staleAttemptDoesNotPromoteAfterConcurrentDisconnect() {
        val tempDir = createTempDir()
        val manager = newManager(tempDir)
        lateinit var fake: FakeSshConnection
        manager.connectionFactory = { id ->
            FakeSshConnection(
                CoroutineScope(SupervisorJob() + Dispatchers.Default),
                FakeContext(tempDir),
            ).also { fake = it }
        }

        val id = manager.openSession(spec())
        manager.beginConnectIfNeeded(id, 80, 24, 8, 16)

        // Wait for attemptConnect() to actually be suspended inside connect().
        waitUntil(message = "timed out waiting for connect() to be reached") { fake.connectStarted }

        // Reach into the running SessionManager the same way SshConnection's real reader coroutine
        // would: fire the disconnect callback for this id while connect() is still suspended.
        handleDisconnected(manager, id, clean = false) // unclean drop -> RECONNECTING

        assertEquals(SessionStatus.RECONNECTING, summaryOf(manager, id).status)

        // Let the stale connect() attempt finish successfully, then check right away: it must not
        // overwrite the RECONNECTING status the fresher generation just set.
        fake.connectGate.complete(Unit)
        Thread.sleep(50) // give the stale attemptConnect() a chance to (wrongly) land its promotion
        assertNotEquals(
            "a stale attempt must never promote straight to CONNECTED",
            SessionStatus.CONNECTED,
            summaryOf(manager, id).status,
        )
    }

    /** The CONNECTED promotion holds the entry lock, so a drop cannot land between its check and its writes. */
    @Test
    fun drop_cannotInterleaveWithTheConnectedPromotion() {
        val tempDir = createTempDir()
        lateinit var manager: SessionManager
        var id = 0L
        var dropBlocked: Boolean? = null
        var drop: Thread? = null
        manager = newManager(tempDir, onReconnected = {
            drop = Thread { handleDisconnected(manager, id, clean = true) }.apply { start(); join(500) }
            dropBlocked = drop!!.isAlive
        })
        manager.connectionFactory = { _ ->
            FakeSshConnection(CoroutineScope(SupervisorJob() + Dispatchers.Default), FakeContext(tempDir))
                .apply { connectGate.complete(Unit) }
        }
        id = manager.openSession(spec())
        manager.beginConnectIfNeeded(id, 80, 24, 8, 16)
        waitUntil(message = "timed out waiting for the promotion") { dropBlocked != null }
        drop!!.join(5_000)

        assertEquals(true, dropBlocked)
        assertEquals(SessionStatus.DISCONNECTED, summaryOf(manager, id).status)
    }

    /** A drop arriving while a stale attempt is still writing its failure must win. */
    @Test
    fun drop_duringTheFailureWriteIsNotOverwritten() {
        val tempDir = createTempDir()
        val manager = newManager(tempDir)
        lateinit var fake: FakeSshConnection
        manager.connectionFactory = { _ ->
            FakeSshConnection(CoroutineScope(SupervisorJob() + Dispatchers.Default), FakeContext(tempDir)).also { fake = it }
        }
        val id = manager.openSession(spec())
        manager.beginConnectIfNeeded(id, 80, 24, 8, 16)
        waitUntil(message = "timed out waiting for connect()") { fake.connectStarted }

        var drop: Thread? = null
        fake.connectError = object : java.io.IOException() {
            // Read while the failure is being written.
            override val message: String
                get() {
                    if (drop == null) {
                        drop = Thread { handleDisconnected(manager, id, clean = true) }.apply { start(); join(500) }
                    }
                    return "boom"
                }
        }
        fake.connectGate.complete(Unit)
        waitUntil(message = "timed out waiting for the drop") { drop?.isAlive == false }
        Thread.sleep(100)

        assertEquals(SessionStatus.DISCONNECTED, summaryOf(manager, id).status)
        assertNull(summaryOf(manager, id).error)
    }

    @Test
    fun closeSession_stopsAStillRunningAttemptFromStartingForwards() {
        val tempDir = createTempDir()
        val hostDao = EmptyHostDao()
        val forwards = FakePortForwardDao()
        val manager = newManager(tempDir, hostDao, portForwardDao = forwards)
        lateinit var fake: FakeSshConnection
        manager.connectionFactory = { _ ->
            FakeSshConnection(CoroutineScope(SupervisorJob() + Dispatchers.Default), FakeContext(tempDir)).also { fake = it }
        }
        val id = manager.openSession(spec().copy(hostId = 1L))
        manager.beginConnectIfNeeded(id, 80, 24, 8, 16)
        waitUntil(message = "timed out waiting for connect()") { fake.connectStarted }

        manager.closeSession(id)
        fake.connectGate.complete(Unit)
        // Stamped after the auto-start step, so the attempt is past it.
        waitUntil(message = "timed out waiting for the attempt to finish") { hostDao.touchCalls.get() == 1 }

        assertEquals(0, forwards.hostQueries.get())
    }

    @Test
    fun forwardFailure_namesThePrivilegedPortLimit() {
        val denied = java.net.BindException("bind failed: EACCES (Permission denied)")
        assertEquals("Android doesn't allow apps to use ports below 1024", describeForwardFailure(denied, 80))
        assertEquals("Port already in use", describeForwardFailure(denied, 8080))
        assertEquals("Port already in use", describeForwardFailure(java.net.BindException("bind failed: EADDRINUSE"), 80))
    }

    @Test
    fun tabClosedWhileADropIsBeingHandled_postsNoAlert() {
        val live = openForwarding(emptyList())
        live.connection.onStopAllForwards = { live.manager.closeSession(live.id) }
        alerts.clear()

        handleDisconnected(live.manager, live.id, clean = false)

        assertEquals(listOf("forget"), alerts.toList())
    }

    /** `reconnectNow` must not touch a session that's mid-connect or already connected. */
    @Test
    fun reconnectNow_noOpsWhileConnectingOrConnected() {
        val tempDir = createTempDir()
        val manager = newManager(tempDir)
        val factoryCalls = AtomicInteger(0)
        lateinit var fake: FakeSshConnection
        manager.connectionFactory = { id ->
            factoryCalls.incrementAndGet()
            FakeSshConnection(
                CoroutineScope(SupervisorJob() + Dispatchers.Default),
                FakeContext(tempDir),
            ).also { fake = it }
        }

        val id = manager.openSession(spec())
        manager.beginConnectIfNeeded(id, 80, 24, 8, 16)
        waitUntil(message = "timed out waiting for connect() to be reached") { fake.connectStarted }

        var callsBefore = factoryCalls.get()
        manager.reconnectNow(id) // status is CONNECTING -> must no-op
        assertEquals(callsBefore, factoryCalls.get())

        fake.connectGate.complete(Unit)
        waitUntil(message = "timed out waiting for CONNECTED") {
            summaryOf(manager, id).status == SessionStatus.CONNECTED
        }

        manager.reconnectNow(id) // status is CONNECTED -> must no-op too
        assertEquals(callsBefore, factoryCalls.get())
    }

    private fun emulator(): TerminalEmulator = TerminalEmulator(
        object : TerminalOutput() {
            override fun write(data: ByteArray, offset: Int, count: Int) {}
            override fun titleChanged(oldTitle: String?, newTitle: String?) {}
            override fun onCopyTextToClipboard(text: String?) {}
            override fun onPasteTextFromClipboard() {}
            override fun onBell() {}
            override fun onColorsChanged() {}
        },
        20, 4, 0, 0, 100,
        object : TerminalSessionClient {
            override fun onTerminalCursorStateChange(state: Boolean) {}
            override fun getTerminalCursorStyle(): Int? = null
            override fun logError(tag: String, message: String) {}
            override fun logWarn(tag: String, message: String) {}
            override fun logInfo(tag: String, message: String) {}
            override fun logDebug(tag: String, message: String) {}
            override fun logVerbose(tag: String, message: String) {}
        },
    )

    /** "Retry now" during the backoff wait cuts it short and starts one attempt, however often it is tapped. */
    @Test
    fun retryNow_duringBackoff_startsExactlyOneAttempt() {
        val tempDir = createTempDir()
        val manager = newManager(tempDir)
        val connections = CopyOnWriteArrayList<FakeSshConnection>()
        manager.connectionFactory = { _ ->
            FakeSshConnection(CoroutineScope(SupervisorJob() + Dispatchers.Default), FakeContext(tempDir))
                .also {
                    connections += it
                    // The retry is held in flight so a second attempt would be visible beside it.
                    if (connections.size == 1) it.connectGate.complete(Unit)
                }
        }
        val id = manager.openSession(spec())
        manager.beginConnectIfNeeded(id, 80, 24, 8, 16)
        waitUntil(message = "timed out waiting for CONNECTED") { summaryOf(manager, id).status == SessionStatus.CONNECTED }

        handleDisconnected(manager, id, clean = false)
        waitUntil(message = "timed out waiting for the backoff wait") { summaryOf(manager, id).nextRetryAtElapsedRealtime != null }
        val tapped = System.nanoTime()
        repeat(3) { manager.reconnectNow(id) }
        waitUntil(message = "timed out waiting for the retry") { connections.size == 2 && connections[1].connectStarted }
        assertTrue("the 2s wait should have been cut short", (System.nanoTime() - tapped) / 1_000_000 < 1_500)

        manager.reconnectNow(id) // CONNECTING now -> no-op
        Thread.sleep(200)
        assertEquals(2, connections.size)
        assertEquals(SessionStatus.CONNECTING, summaryOf(manager, id).status)

        connections[1].connectGate.complete(Unit)
        waitUntil(message = "timed out waiting for CONNECTED") { summaryOf(manager, id).status == SessionStatus.CONNECTED }
        Thread.sleep(200)
        assertEquals(2, connections.size)
    }

    /** A manual retry of a failed saved host dials what the host says now; a retry that loses the claim leaves the spec alone. */
    @Test
    fun reconnectNow_withFreshSpec_dialsItOnlyIfTheRetryWins() {
        val tempDir = createTempDir()
        val manager = newManager(tempDir)
        val connections = CopyOnWriteArrayList<FakeSshConnection>()
        manager.connectionFactory = { _ ->
            FakeSshConnection(CoroutineScope(SupervisorJob() + Dispatchers.Default), FakeContext(tempDir)).also {
                connections += it
                if (connections.size == 1) it.connectError = java.io.IOException("boom")
                it.connectGate.complete(Unit)
            }
        }
        val id = manager.openSession(spec())
        manager.beginConnectIfNeeded(id, 80, 24, 8, 16)
        waitUntil(message = "timed out waiting for FAILED") { summaryOf(manager, id).status == SessionStatus.FAILED }
        assertEquals("example.invalid:22", connections[0].dialled)

        val edited = spec().copy(hostname = "edited.invalid", port = 2222)
        manager.reconnectNow(id, edited)
        // The quick connect password save reads summaries straight after a retry.
        assertNotEquals(SessionStatus.FAILED, summaryOf(manager, id).status)
        waitUntil(message = "timed out waiting for CONNECTED") { summaryOf(manager, id).status == SessionStatus.CONNECTED }
        assertEquals("edited.invalid:2222", connections[1].dialled)
        assertEquals("user@edited.invalid:2222", summaryOf(manager, id).label)

        manager.reconnectNow(id, spec().copy(hostname = "late.invalid")) // CONNECTED: loses the claim
        Thread.sleep(100)
        assertEquals(2, connections.size)
        assertEquals("user@edited.invalid:2222", summaryOf(manager, id).label)
    }

    private fun consentedKeys(vararg ids: Long): List<AgentKey> {
        val pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
        return ids.map { AgentKey(pair.private, pair.public, "key$it", credentialId = it) }
    }

    /** Opens a session that connected once with [keys] and then ended cleanly, ready for a manual retry. */
    private fun endedSessionWith(keys: List<AgentKey>): Triple<SessionManager, Long, CopyOnWriteArrayList<FakeSshConnection>> {
        val tempDir = createTempDir()
        val manager = newManager(tempDir)
        val connections = CopyOnWriteArrayList<FakeSshConnection>()
        manager.connectionFactory = { _ ->
            FakeSshConnection(CoroutineScope(SupervisorJob() + Dispatchers.Default), FakeContext(tempDir)).also {
                connections += it
                if (connections.size == 1) it.connectGate.complete(Unit)
            }
        }
        val id = manager.openSession(spec(), keys)
        manager.beginConnectIfNeeded(id, 80, 24, 8, 16)
        waitUntil(message = "timed out waiting for CONNECTED") { summaryOf(manager, id).status == SessionStatus.CONNECTED }
        handleDisconnected(manager, id, clean = true)
        return Triple(manager, id, connections)
    }

    private fun awaitDial(connections: List<FakeSshConnection>, index: Int) =
        waitUntil(message = "timed out waiting for connect() #$index") { connections.size > index && connections[index].connectStarted }

    /** Consent was given for one destination; a retry that edited the host to another must not carry it over. */
    @Test
    fun reconnectNow_toADifferentHostNeverReusesTheOldKeys() {
        val (manager, id, connections) = endedSessionWith(consentedKeys(1))
        manager.reconnectNow(id, spec().copy(hostname = "other.invalid"), emptyList())
        awaitDial(connections, 1)
        assertEquals(0, connections[1].agentKeysSeen?.size)
        assertEquals(0, manager.agentKeysOf(id).size)
    }

    @Test
    fun reconnectNow_forwardsOnlyTheKeysItIsGiven() {
        val (manager, id, connections) = endedSessionWith(consentedKeys(1, 2))
        manager.reconnectNow(id, spec().copy(port = 2222), consentedKeys(7))
        awaitDial(connections, 1)
        assertEquals(listOf(7L), connections[1].agentKeysSeen?.map { it.credentialId })
    }

    @Test
    fun reconnectNow_toADifferentHostDropsKeysAfterAFailedFirstConnectThere() {
        val (manager, id, connections) = endedSessionWith(consentedKeys(1))
        manager.reconnectNow(id, spec().copy(hostname = "other.invalid"), consentedKeys(7))
        awaitDial(connections, 1)
        connections[1].connectError = java.io.IOException("boom")
        connections[1].connectGate.complete(Unit)
        waitUntil(message = "timed out waiting for FAILED") { summaryOf(manager, id).status == SessionStatus.FAILED }
        assertEquals(0, manager.agentKeysOf(id).size)
    }

    @Test
    fun reconnectNow_toTheSameHostKeepsTheKeysItIsGiven() {
        val keys = consentedKeys(1)
        val (manager, id, connections) = endedSessionWith(keys)
        manager.reconnectNow(id, spec(), manager.agentKeysOf(id))
        awaitDial(connections, 1)
        assertEquals(listOf(1L), connections[1].agentKeysSeen?.map { it.credentialId })
    }

    @Test
    fun reconnectNow_thatLosesTheClaimChangesNeitherSpecNorKeys() {
        val (manager, id, connections) = endedSessionWith(consentedKeys(1))
        manager.reconnectNow(id) // wins: the fake never completes this connect, so the tab stays CONNECTING
        awaitDial(connections, 1)
        manager.reconnectNow(id, spec().copy(hostname = "late.invalid"), consentedKeys(9))
        assertEquals("user@example.invalid:22", summaryOf(manager, id).label)
        assertEquals(listOf(1L), manager.agentKeysOf(id).map { it.credentialId })
        assertEquals(spec().hostname, manager.specOf(id)?.hostname)
    }

    /** A report from an attempt that has been replaced must not land on the new one. */
    @Test
    fun progress_fromASupersededAttemptIsIgnored() {
        val tempDir = createTempDir()
        val manager = newManager(tempDir)
        val connections = CopyOnWriteArrayList<FakeSshConnection>()
        manager.connectionFactory = { _ ->
            FakeSshConnection(CoroutineScope(SupervisorJob() + Dispatchers.Default), FakeContext(tempDir)).also {
                connections += it
                if (connections.size == 1) {
                    it.connectError = java.io.IOException("boom")
                    it.connectGate.complete(Unit)
                }
            }
        }
        val id = manager.openSession(spec())
        manager.beginConnectIfNeeded(id, 80, 24, 8, 16)
        waitUntil(message = "timed out waiting for FAILED") { summaryOf(manager, id).status == SessionStatus.FAILED }
        val stale = connections[0].progressSink!!

        manager.reconnectNow(id)
        waitUntil(message = "timed out waiting for the retry") { connections.size == 2 && connections[1].connectStarted }
        assertNull(summaryOf(manager, id).progress)

        stale(0, ConnectStep.SIGNING_IN)
        assertNull(summaryOf(manager, id).progress)

        connections[1].progressSink!!(0, ConnectStep.VERIFYING)
        assertEquals(ConnectStep.VERIFYING, summaryOf(manager, id).progress?.step)
        assertEquals(listOf("example.invalid"), summaryOf(manager, id).progress?.route)
    }

    /** The failed hop comes from the last reported step, and the attempt's own exception reaches the failure untouched. */
    @Test
    fun failure_namesTheHopTheAttemptDiedOn() {
        val tempDir = createTempDir()
        val manager = newManager(tempDir)
        lateinit var fake: FakeSshConnection
        manager.connectionFactory = { _ ->
            FakeSshConnection(CoroutineScope(SupervisorJob() + Dispatchers.Default), FakeContext(tempDir)).also { fake = it }
        }
        val hop = ProxyHop("bastion.invalid", 22, "jump", AuthMethod.Password("x"), hostId = 7L)
        val id = manager.openSession(spec().copy(proxyHops = listOf(hop)))
        manager.beginConnectIfNeeded(id, 80, 24, 8, 16)
        waitUntil(message = "timed out waiting for connect()") { fake.connectStarted }
        fake.progressSink!!(0, ConnectStep.CONNECTING)
        fake.connectError = java.net.ConnectException("refused")
        fake.connectGate.complete(Unit)
        waitUntil(message = "timed out waiting for FAILED") { summaryOf(manager, id).status == SessionStatus.FAILED }

        val failure = summaryOf(manager, id).failure!!
        assertEquals("Couldn't reach jump host bastion.invalid:22", failure.heading)
        assertEquals(7L, failure.hostId)
    }

    /** The old screen survives a drop and a failed retry, and is released when a new connection takes over. */
    @Test
    fun lastEmulator_keptThroughAFailedRetryAndReplacedOnSuccess() {
        val tempDir = createTempDir()
        val manager = newManager(tempDir)
        val connections = CopyOnWriteArrayList<FakeSshConnection>()
        val first = emulator()
        val second = emulator()
        manager.connectionFactory = { _ ->
            FakeSshConnection(CoroutineScope(SupervisorJob() + Dispatchers.Default), FakeContext(tempDir)).also {
                connections += it
                when (connections.size) {
                    1 -> it.emulatorOnConnect = first
                    2 -> it.connectError = java.io.IOException("boom")
                    else -> it.emulatorOnConnect = second
                }
                it.connectGate.complete(Unit)
            }
        }
        val id = manager.openSession(spec())
        manager.beginConnectIfNeeded(id, 80, 24, 8, 16)
        waitUntil(message = "timed out waiting for CONNECTED") { summaryOf(manager, id).status == SessionStatus.CONNECTED }
        assertSame(first, summaryOf(manager, id).connection.emulatorOrNull)
        assertNull(summaryOf(manager, id).lastEmulator)

        handleDisconnected(manager, id, clean = false)
        waitUntil(message = "timed out waiting for the backoff wait") { summaryOf(manager, id).nextRetryAtElapsedRealtime != null }
        manager.reconnectNow(id)
        waitUntil(message = "timed out waiting for the failed retry") {
            summaryOf(manager, id).let { it.failure != null && it.nextRetryAtElapsedRealtime != null }
        }
        val failed = summaryOf(manager, id)
        assertEquals(SessionStatus.RECONNECTING, failed.status)
        assertSame(first, failed.lastEmulator)
        assertEquals("Couldn't connect to example.invalid:22", failed.failure?.heading)

        manager.reconnectNow(id)
        waitUntil(message = "timed out waiting for CONNECTED") { summaryOf(manager, id).status == SessionStatus.CONNECTED }
        val live = summaryOf(manager, id)
        assertSame(second, live.connection.emulatorOrNull)
        assertNull(live.lastEmulator)
    }

    /** A signature the user refused is not retried on a timer, and surfaces as FAILED instead of RECONNECTING. */
    @Test
    fun refusedSignature_endsTheBackoffAsFailed() {
        val tempDir = createTempDir()
        val manager = newManager(tempDir)
        val connections = CopyOnWriteArrayList<FakeSshConnection>()
        manager.connectionFactory = { _ ->
            FakeSshConnection(CoroutineScope(SupervisorJob() + Dispatchers.Default), FakeContext(tempDir)).also {
                connections += it
                if (connections.size == 2) {
                    it.connectError = UserAuthException("no", SignatureRefused(SignRefusal.DECLINED))
                }
                it.connectGate.complete(Unit)
            }
        }
        val id = manager.openSession(spec())
        manager.beginConnectIfNeeded(id, 80, 24, 8, 16)
        waitUntil(message = "timed out waiting for CONNECTED") { summaryOf(manager, id).status == SessionStatus.CONNECTED }
        handleDisconnected(manager, id, clean = false)
        waitUntil(message = "timed out waiting for the backoff wait") { summaryOf(manager, id).nextRetryAtElapsedRealtime != null }
        manager.reconnectNow(id)
        waitUntil(message = "timed out waiting for FAILED") { summaryOf(manager, id).status == SessionStatus.FAILED }
        assertEquals(FailureKind.SIGN_REFUSED, summaryOf(manager, id).failure?.kind)
        assertEquals("stopped: You refused the signature.", alerts.last())
        Thread.sleep(300)
        assertEquals(2, connections.size)
    }

    private fun backoffStopsOn(error: Throwable, reason: String) {
        val tempDir = createTempDir()
        val manager = newManager(tempDir)
        val connections = CopyOnWriteArrayList<FakeSshConnection>()
        manager.connectionFactory = { _ ->
            FakeSshConnection(CoroutineScope(SupervisorJob() + Dispatchers.Default), FakeContext(tempDir)).also {
                connections += it
                if (connections.size == 2) it.connectError = error
                it.connectGate.complete(Unit)
            }
        }
        val id = manager.openSession(spec())
        manager.beginConnectIfNeeded(id, 80, 24, 8, 16)
        waitUntil(message = "timed out waiting for CONNECTED") { summaryOf(manager, id).status == SessionStatus.CONNECTED }
        handleDisconnected(manager, id, clean = false)
        waitUntil(message = "timed out waiting for the backoff wait") { summaryOf(manager, id).nextRetryAtElapsedRealtime != null }
        manager.reconnectNow(id)
        waitUntil(message = "expected the loop to end FAILED") { summaryOf(manager, id).status == SessionStatus.FAILED }
        assertTrue(summaryOf(manager, id).error != null)
        assertEquals("stopped: $reason", alerts.last())

        manager.reconnectNow(id)
        waitUntil(message = "timed out waiting for the manual retry") { summaryOf(manager, id).status == SessionStatus.CONNECTED }
        assertEquals(3, connections.size)
        waitUntil(message = "the stopped notification was never replaced") { alerts.last() == "reconnected" }
        manager.closeSession(id)
        assertEquals("forget", alerts.last())
    }

    @Test
    fun rejectedCredentials_endTheBackoffAsFailed() {
        backoffStopsOn(UserAuthException("Exhausted available authentication methods", UserAuthException("password auth failed")), "Sign-in failed.")
    }

    @Test
    fun rejectedHostKey_endsTheBackoffAsFailed() {
        backoffStopsOn(TransportException(DisconnectReason.HOST_KEY_NOT_VERIFIABLE, "server says: hunter2"), "The server's host key wasn't accepted.")
    }

    /** A retry raises a 2FA prompt, [answer] deals with it, and the transport then turns out to be dead. */
    private fun retryThatLosesItsTransport(answer: (KeyboardInteractivePrompt) -> Unit): Pair<SessionManager, Long> {
        val tempDir = createTempDir()
        val gate = KeyboardInteractiveGate()
        val provider = gate.newProvider()
        val manager = newManager(tempDir, gate = gate)
        val connections = CopyOnWriteArrayList<FakeSshConnection>()
        manager.connectionFactory = { _ ->
            FakeSshConnection(CoroutineScope(SupervisorJob() + Dispatchers.Default), FakeContext(tempDir)).also {
                connections += it
                if (connections.size == 1) it.connectGate.complete(Unit)
            }
        }
        val id = manager.openSession(spec().copy(authMethod = AuthMethod.KeyboardInteractive(provider)))
        manager.beginConnectIfNeeded(id, 80, 24, 8, 16)
        waitUntil(message = "timed out waiting for CONNECTED") { summaryOf(manager, id).status == SessionStatus.CONNECTED }
        handleDisconnected(manager, id, clean = false)
        waitUntil(message = "timed out waiting for the backoff wait") { summaryOf(manager, id).nextRetryAtElapsedRealtime != null }
        manager.reconnectNow(id)
        awaitDial(connections, 1)

        val prompting = promptFrom(gate, provider)
        answer(gate.pending.value.values.single())
        connections[1].connectError = UserAuthException("Exhausted", TransportException("Broken transport; encountered EOF"))
        connections[1].connectGate.complete(Unit)
        waitUntil(message = "timed out waiting for the failure") { summaryOf(manager, id).failure != null }
        prompting.join(5_000)
        return manager to id
    }

    @Test
    fun cancelledPrompt_endsTheBackoffEvenWhenTheTransportDiedMeanwhile() {
        val (manager, id) = retryThatLosesItsTransport { it.respond("") }
        assertEquals(SessionStatus.FAILED, summaryOf(manager, id).status)
    }

    @Test
    fun answeredOrAbandonedPrompt_keepsRetryingAfterATransportFailure() {
        for (answer in listOf<(KeyboardInteractivePrompt) -> Unit>({ it.respond("123456") }, {})) {
            val (manager, id) = retryThatLosesItsTransport(answer)
            assertEquals(SessionStatus.RECONNECTING, summaryOf(manager, id).status)
            manager.closeSession(id)
        }
    }

    /** `reconnectNow` on a DISCONNECTED or FAILED session replaces the connection and retries. */
    @Test
    fun reconnectNow_replacesConnectionWhenDisconnectedOrFailed() {
        val tempDir = createTempDir()
        val manager = newManager(tempDir)
        val factoryCalls = AtomicInteger(0)
        val connections = CopyOnWriteArrayList<FakeSshConnection>()
        manager.connectionFactory = { id ->
            factoryCalls.incrementAndGet()
            FakeSshConnection(
                CoroutineScope(SupervisorJob() + Dispatchers.Default),
                FakeContext(tempDir),
            ).also { connections += it }
        }

        // DISCONNECTED case: a clean drop while still connecting.
        val disconnectedId = manager.openSession(spec())
        manager.beginConnectIfNeeded(disconnectedId, 80, 24, 8, 16)
        waitUntil(message = "timed out waiting for connect() to be reached") {
            connections.size >= 1 && connections[0].connectStarted
        }
        handleDisconnected(manager, disconnectedId, clean = true)
        assertEquals(SessionStatus.DISCONNECTED, summaryOf(manager, disconnectedId).status)

        var callsBefore = factoryCalls.get()
        manager.reconnectNow(disconnectedId)
        assertEquals(callsBefore + 1, factoryCalls.get())
        assertEquals(1, connections[0].disconnectCalls)
        // Once from handleDisconnected's own drop handling above, once from reconnectNow's own call
        // (see its doc) - reconnectNow doesn't know whether the entry it's replacing already had its
        // forwards released, so it always releases them again itself.
        assertEquals(2, connections[0].stopAllForwardsCalls)

        // FAILED case: connect() throws outright, no drop callback involved.
        val failedId = manager.openSession(spec())
        manager.beginConnectIfNeeded(failedId, 80, 24, 8, 16)
        waitUntil(message = "timed out waiting for connect() to be reached") {
            connections.size >= 3 && connections[2].connectStarted
        }
        connections[2].connectError = java.io.IOException("boom")
        connections[2].connectGate.complete(Unit)
        waitUntil(message = "timed out waiting for FAILED") {
            summaryOf(manager, failedId).status == SessionStatus.FAILED
        }

        callsBefore = factoryCalls.get()
        manager.reconnectNow(failedId)
        assertEquals(callsBefore + 1, factoryCalls.get())
    }

    /** "Most used" counts reaching for a host, not network instability: a reconnect must not count. */
    @Test
    fun reconnectAfterDrop_countsOnceButTouchesLastConnectedEveryAttempt() {
        val tempDir = createTempDir()
        val hostDao = EmptyHostDao()
        val context = FakeContext(tempDir)
        val manager = newManager(tempDir, hostDao, context = context)
        val factoryCalls = AtomicInteger(0)
        manager.connectionFactory = { id ->
            factoryCalls.incrementAndGet()
            FakeSshConnection(
                CoroutineScope(SupervisorJob() + Dispatchers.Default),
                FakeContext(tempDir),
            ).apply { connectGate.complete(Unit) }
        }

        val id = manager.openSession(spec().copy(hostId = 1L))
        manager.beginConnectIfNeeded(id, 80, 24, 8, 16)
        waitUntil(message = "timed out waiting for first touch") { hostDao.touchCalls.get() == 1 }

        handleDisconnected(manager, id, clean = true)
        manager.reconnectNow(id)
        waitUntil(message = "timed out waiting for second touch") {
            hostDao.touchCalls.get() == 2 && hostDao.countConnectCalls.get() >= 1
        }

        assertEquals(2, factoryCalls.get())
        assertEquals(2, hostDao.touchCalls.get())
        assertEquals(1, hostDao.countConnectCalls.get())
        assertEquals(1, useCount(context))
    }

    @Test
    fun failedConnect_isNotAUse() {
        val tempDir = createTempDir()
        val context = FakeContext(tempDir)
        val manager = newManager(tempDir, context = context)
        manager.connectionFactory = {
            FakeSshConnection(CoroutineScope(SupervisorJob() + Dispatchers.Default), FakeContext(tempDir)).apply {
                connectError = java.io.IOException("boom")
                connectGate.complete(Unit)
            }
        }

        val id = manager.openSession(spec())
        manager.beginConnectIfNeeded(id, 80, 24, 8, 16)
        waitUntil(message = "timed out waiting for FAILED") {
            summaryOf(manager, id).status == SessionStatus.FAILED
        }

        assertEquals(0, useCount(context))
    }

    @Test
    fun quickConnect_isAUse() {
        val tempDir = createTempDir()
        val context = FakeContext(tempDir)
        val manager = newManager(tempDir, context = context)
        manager.connectionFactory = {
            FakeSshConnection(CoroutineScope(SupervisorJob() + Dispatchers.Default), FakeContext(tempDir))
                .apply { connectGate.complete(Unit) }
        }

        val id = manager.openSession(spec().copy(hostId = null))
        manager.beginConnectIfNeeded(id, 80, 24, 8, 16)

        waitUntil(message = "quick connect was never counted") { useCount(context) == 1 }
    }

    private fun useCount(context: Context) =
        context.getSharedPreferences("shellwave_prefs", Context.MODE_PRIVATE).getInt("support_use_count", 0)

    /**
     * `closeSession` must complete a still-pending keyboard-interactive prompt for that session
     * rather than leaving it (and attemptConnect's `finally`) blocked forever - see closeSession's
     * own doc on this deadlock hazard.
     */
    @Test
    fun closeSession_completesAPendingKeyboardInteractivePrompt() {
        val tempDir = createTempDir()
        val gate = KeyboardInteractiveGate()
        val provider = gate.newProvider()
        val kiSpec = spec().copy(authMethod = AuthMethod.KeyboardInteractive(provider))

        val context = FakeContext(tempDir)
        val manager = SessionManager(
            context,
            EmptyHostDao(),
            FakeTerminalProfileDao(),
            FakeColorSchemeDao(),
            FakePortForwardDao(),
            HostVerificationGate(),
            gate,
            NoopSessionAlerts(context),
        )
        manager.connectionFactory = { id ->
            FakeSshConnection(
                CoroutineScope(SupervisorJob() + Dispatchers.Default),
                FakeContext(tempDir),
            )
        }

        val id = manager.openSession(kiSpec)
        manager.beginConnectIfNeeded(id, 80, 24, 8, 16)
        gate.label(provider, "test")

        var promptAnswered = false
        val promptThread = Thread {
            promptAnswered = runBlocking {
                // getResponse() blocks on the same deferred closeSession() must complete.
                provider.getResponse("password:", false)
                true
            }
        }
        promptThread.start()

        waitUntil(message = "timed out waiting for the keyboard-interactive prompt to register") {
            gate.pending.value.isNotEmpty()
        }
        manager.closeSession(id)
        promptThread.join(5_000)

        assertTrue(
            "closeSession must unblock a coroutine waiting on a pending keyboard-interactive prompt",
            promptAnswered,
        )
        assertFalse(promptThread.isAlive)
    }

    private class Hopping(
        val manager: SessionManager,
        val id: Long,
        val gate: KeyboardInteractiveGate,
        val jump: ChallengeResponseProvider,
        val connection: FakeSshConnection,
    )

    private fun openThroughAnInteractiveJumpHost(): Hopping {
        val tempDir = createTempDir()
        val gate = KeyboardInteractiveGate()
        val jump = gate.newProvider()
        val context = FakeContext(tempDir)
        val manager = SessionManager(
            context,
            EmptyHostDao(),
            FakeTerminalProfileDao(),
            FakeColorSchemeDao(),
            FakePortForwardDao(),
            HostVerificationGate(),
            gate,
            NoopSessionAlerts(context),
        )
        lateinit var fake: FakeSshConnection
        manager.connectionFactory = { _ ->
            FakeSshConnection(CoroutineScope(SupervisorJob() + Dispatchers.Default), FakeContext(tempDir)).also { fake = it }
        }
        val hop = ProxyHop("bastion.invalid", 22, "jump", AuthMethod.KeyboardInteractive(jump))
        val id = manager.openSession(spec().copy(proxyHops = listOf(hop)))
        manager.beginConnectIfNeeded(id, 80, 24, 8, 16)
        waitUntil(message = "timed out waiting for connect()") { fake.connectStarted }
        return Hopping(manager, id, gate, jump, fake)
    }

    private fun promptFrom(gate: KeyboardInteractiveGate, provider: ChallengeResponseProvider): Thread =
        Thread { provider.getResponse("password:", false) }.apply {
            isDaemon = true
            start()
            waitUntil(message = "timed out waiting for the prompt") { gate.pending.value.isNotEmpty() }
        }

    @Test
    fun jumpHostPrompt_namesTheHopAndTheLabelGoesWithTheAttempt() {
        val hopping = openThroughAnInteractiveJumpHost()
        val prompting = promptFrom(hopping.gate, hopping.jump)
        assertEquals("jump host jump@bastion.invalid", hopping.gate.pending.value.values.single().sessionLabel)
        hopping.gate.pending.value.values.single().respond("x")
        prompting.join(5_000)

        hopping.connection.connectGate.complete(Unit)
        waitUntil(message = "timed out waiting for CONNECTED") { summaryOf(hopping.manager, hopping.id).status == SessionStatus.CONNECTED }
        waitUntil(message = "timed out waiting for the label to clear") {
            val after = promptFrom(hopping.gate, hopping.jump)
            val label = hopping.gate.pending.value.values.single().sessionLabel
            hopping.gate.pending.value.values.single().respond("x")
            after.join(5_000)
            label.isEmpty()
        }
    }

    @Test
    fun attemptCancelledBeforeDialling_leavesNoPromptLabelBehind() {
        val gate = KeyboardInteractiveGate()
        val provider = gate.newProvider()
        val reached = CompletableDeferred<Unit>()
        val profiles = FakeTerminalProfileDao {
            reached.complete(Unit)
            throw CancellationException()
        }
        val tempDir = createTempDir()
        val manager = newManager(tempDir, gate = gate, terminalProfileDao = profiles)
        manager.connectionFactory = { _ ->
            FakeSshConnection(CoroutineScope(SupervisorJob() + Dispatchers.Default), FakeContext(tempDir))
        }
        val id = manager.openSession(spec().copy(authMethod = AuthMethod.KeyboardInteractive(provider)))
        manager.beginConnectIfNeeded(id, 80, 24, 8, 16)
        runBlocking { withTimeout(5_000) { reached.await() } }

        val prompting = promptFrom(gate, provider)
        assertEquals("", gate.pending.value.values.single().sessionLabel)
        gate.pending.value.values.single().respond("x")
        prompting.join(5_000)
    }

    @Test
    fun closeSession_completesAJumpHostsPendingPrompt() {
        val hopping = openThroughAnInteractiveJumpHost()
        val prompting = promptFrom(hopping.gate, hopping.jump)
        hopping.manager.closeSession(hopping.id)
        prompting.join(5_000)
        assertFalse(prompting.isAlive)
    }

    /**
     * A corrupt/unrecognised `type` column on a saved forward must publish a FAILED tunnel status
     * with a message, not throw out of `startForwardInternal`.
     */
    @Test
    fun startForward_corruptTypeRow_publishesFailedInsteadOfCrashing() = runBlocking {
        val tempDir = createTempDir()
        val manager = newManager(tempDir)
        lateinit var fake: FakeSshConnection
        manager.connectionFactory = { id ->
            FakeSshConnection(
                CoroutineScope(SupervisorJob() + Dispatchers.Default),
                FakeContext(tempDir),
            ).also { fake = it }
        }

        val id = manager.openSession(spec())
        manager.beginConnectIfNeeded(id, 80, 24, 8, 16)
        waitUntil(message = "timed out waiting for connect() to be reached") { fake.connectStarted }
        fake.connectGate.complete(Unit)
        waitUntil(message = "timed out waiting for CONNECTED") {
            summaryOf(manager, id).status == SessionStatus.CONNECTED
        }

        val corrupt = PortForwardEntity(
            id = 1,
            hostId = 1,
            type = "NOT_A_REAL_TYPE",
            bindAddress = null,
            bindPort = 8080,
            targetHost = null,
            targetPort = null,
            autoStart = false,
        )

        manager.startForward(id, corrupt) // must not throw

        val tunnel = summaryOf(manager, id).tunnels.first { it.forwardId == 1L }
        assertEquals(TunnelState.FAILED, tunnel.state)
        assertTrue(tunnel.error?.contains("Unrecognised forward type") == true)
    }

    /**
     * A FAILED attempt inside `reconnectWithBackoff` (`attemptConnect()` throwing rather than dying
     * via `onDisconnected`) must flip the entry back to RECONNECTING and keep retrying on a doubled,
     * capped delay - not stop silently, per reconnectWithBackoff's own comment. Real delays, not a
     * virtual clock: no kotlinx-coroutines-test in this project.
     */
    @Test
    fun backoffResume_failedAttemptFlipsBackToReconnectingAndRetries() {
        val tempDir = createTempDir()
        val manager = newManager(tempDir)
        val callCount = AtomicInteger(0)
        val callTimestamps = CopyOnWriteArrayList<Long>()
        manager.connectionFactory = { id ->
            val call = callCount.incrementAndGet()
            callTimestamps += System.nanoTime()
            FakeSshConnection(
                CoroutineScope(SupervisorJob() + Dispatchers.Default),
                FakeContext(tempDir),
            ).apply {
                // Call 1: the initial connect, succeeds. Call 2: the backoff loop's first retry,
                // fails outright. Call 3: its second retry, succeeds.
                if (call == 2) connectError = java.io.IOException("boom")
                connectGate.complete(Unit)
            }
        }

        val id = manager.openSession(spec())
        manager.beginConnectIfNeeded(id, 80, 24, 8, 16)
        waitUntil(message = "timed out waiting for CONNECTED") {
            summaryOf(manager, id).status == SessionStatus.CONNECTED
        }
        assertEquals(1, callCount.get())

        handleDisconnected(manager, id, clean = false) // unclean -> RECONNECTING, starts the backoff loop
        assertEquals(SessionStatus.RECONNECTING, summaryOf(manager, id).status)

        // Backoff loop's first retry (call 2, ~2s in) fails and must flip back to RECONNECTING
        // rather than getting stuck FAILED.
        waitUntil(timeoutMs = 6_000, message = "timed out waiting for retry #1") { callCount.get() >= 2 }

        // Second retry (call 3, doubled delay: ~4s later) succeeds - only possible if the FAILED
        // retry above did flip back to RECONNECTING and the loop kept going; callCount reaching 3
        // is the real pin, not a status read in between that could pass before the flip-back lands.
        waitUntil(timeoutMs = 8_000, message = "timed out waiting for retry #2 to connect") {
            summaryOf(manager, id).status == SessionStatus.CONNECTED
        }
        assertEquals(3, callCount.get())

        // Pin the doubling itself, not just that a retry eventually happened: the gap between retry
        // #1 and retry #2 must be roughly twice the gap between the initial connect and retry #1 (2s
        // vs 4s), with slack for scheduler jitter - not merely "some retry happened eventually".
        val firstGapMs = (callTimestamps[1] - callTimestamps[0]) / 1_000_000
        val secondGapMs = (callTimestamps[2] - callTimestamps[1]) / 1_000_000
        assertTrue(
            "expected the second backoff gap (${secondGapMs}ms) to be roughly double the first (${firstGapMs}ms)",
            secondGapMs >= firstGapMs * 1.5,
        )
    }

    private class Slots(val manager: SessionManager, val connections: List<FakeSshConnection>, val hostDao: EmptyHostDao)

    private fun slotHarness(forwards: List<PortForwardEntity> = emptyList()): Slots {
        val tempDir = createTempDir()
        val hostDao = EmptyHostDao()
        val dao = FakePortForwardDao().apply { this.forwards = forwards }
        val manager = newManager(tempDir, hostDao = hostDao, portForwardDao = dao)
        val connections = CopyOnWriteArrayList<FakeSshConnection>()
        manager.connectionFactory = { _ ->
            FakeSshConnection(CoroutineScope(SupervisorJob() + Dispatchers.Default), FakeContext(tempDir))
                .also { connections += it }
        }
        return Slots(manager, connections, hostDao)
    }

    /** Lets connection [index] succeed and waits for everything attemptConnect does for a saved host. */
    private fun Slots.finishConnect(index: Int) {
        val touched = hostDao.touchCalls.get()
        awaitDial(connections, index)
        connections[index].connectGate.complete(Unit)
        waitUntil(message = "timed out waiting for connect #$index to finish") { hostDao.touchCalls.get() > touched }
    }

    @Test
    fun slots_areTheLowestFreeOnePerHost_andSurviveAReconnect() {
        val manager = slotHarness().manager
        fun slot(id: Long) = summaryOf(manager, id).slot

        val first = manager.openSession(spec().copy(hostId = 1))
        val second = manager.openSession(spec().copy(hostId = 1))
        assertEquals(1, slot(first))
        assertEquals(2, slot(second))
        assertEquals(1, slot(manager.openSession(spec().copy(hostId = 2))))

        val quick = manager.openSession(spec())
        assertEquals(1, slot(quick))
        assertEquals(2, slot(manager.openSession(spec())))
        assertEquals(1, slot(manager.openSession(spec().copy(username = "other"))))

        manager.closeSession(first)
        assertEquals(2, slot(second))
        assertEquals(1, slot(manager.openSession(spec().copy(hostId = 1))))

        manager.beginConnectIfNeeded(second, 80, 24, 8, 16)
        handleDisconnected(manager, second, clean = true)
        manager.reconnectNow(second)
        assertEquals(2, slot(second))
    }

    @Test
    fun connect_isToldTheSlot_onlyForAResilientSpec() {
        val slots = slotHarness()
        val resilient = spec().copy(hostId = 1, resilientSession = true)
        val ids = listOf(resilient, resilient, spec().copy(hostId = 1)).mapIndexed { index, spec ->
            val id = slots.manager.openSession(spec)
            slots.manager.beginConnectIfNeeded(id, 80, 24, 8, 16)
            awaitDial(slots.connections, index)
            id
        }
        assertEquals(listOf(1, 2, null), slots.connections.map { it.resilientSlotSeen })

        handleDisconnected(slots.manager, ids[1], clean = true)
        slots.manager.reconnectNow(ids[1])
        awaitDial(slots.connections, 3)
        assertEquals(2, slots.connections[3].resilientSlotSeen)
    }

    @Test
    fun resilientBootstrap_namesTheFirstSessionAsBefore_andNumbersTheRest() {
        assertEquals(
            "command -v tmux >/dev/null 2>&1 && exec tmux new -A -s shellwave || " +
                    "echo '[shellwave] tmux not found on this host - staying in a plain shell.'",
            resilientSessionBootstrap(1),
        )
        assertTrue("tmux new -A -s shellwave-2 ||" in resilientSessionBootstrap(2))
    }

    @Test
    fun autoStart_skipsAForwardAnotherSessionToTheHostHasRunning() {
        val forward = PortForwardEntity(
            id = 7, hostId = 1, type = "LOCAL", bindAddress = null, bindPort = 8080,
            targetHost = "localhost", targetPort = 80, autoStart = true,
        )
        val slots = slotHarness(listOf(forward))
        fun open(index: Int): Long {
            val id = slots.manager.openSession(spec().copy(hostId = 1))
            slots.manager.beginConnectIfNeeded(id, 80, 24, 8, 16)
            slots.finishConnect(index)
            return id
        }

        val first = open(0)
        open(1)
        assertEquals(listOf(7L), slots.connections[0].forwardsStarted)
        assertTrue(slots.connections[1].forwardsStarted.isEmpty())

        runBlocking { slots.manager.stopForward(first, forward.id) }
        open(2)
        assertEquals(listOf(7L), slots.connections[2].forwardsStarted)
    }
}

private fun createTempDir(): File =
    kotlin.io.path.createTempDirectory("session-manager-test").toFile().apply { deleteOnExit() }
