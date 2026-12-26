package io.github.lordofpolls.shellwave.ssh

import net.schmizz.sshj.common.DisconnectReason
import net.schmizz.sshj.connection.channel.OpenFailException
import net.schmizz.sshj.transport.TransportException
import net.schmizz.sshj.userauth.UserAuthException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/** [describeConnectFailure] is as much about what it leaves alone as what it rewrites. */
class ConnectFailureTest {
    private val password = AuthMethod.Password("hunter2")
    private val key = AuthMethod.PrivateKey("-----BEGIN OPENSSH PRIVATE KEY-----", null)

    @Test
    fun exhaustedMethods_isRewritten() {
        val message = describeConnectFailure(
            UserAuthException("Exhausted available authentication methods"),
            password
        )

        assertEquals(
            "Authentication failed - the server rejected that username or password.",
            message
        )
        assertFalse(
            "sshj's wording must not survive into user-visible text",
            message.contains("Exhausted")
        )
    }

    @Test
    fun signatureRefusal_beatsExhaustedMethods() {
        val exhausted = UserAuthException(
            "Exhausted available authentication methods",
            UserAuthException("no", SignatureRefused(SignRefusal.DECLINED)),
        )

        assertEquals("You refused the signature.", describeConnectFailure(exhausted, key))
    }

    @Test
    fun exhaustedMethods_namesTheCredentialUsed() {
        val exhausted = UserAuthException("Exhausted available authentication methods")

        assertTrue(describeConnectFailure(exhausted, key).contains("username or key"))
        assertTrue(describeConnectFailure(exhausted, password).contains("username or password"))
    }

    /** A wrong username and a wrong password look identical from here; the server will not say which. */
    @Test
    fun exhaustedMethods_doesNotBlameThePasswordAlone() {
        val message = describeConnectFailure(
            UserAuthException("Exhausted available authentication methods"),
            password
        )

        assertTrue(message.contains("username or password"))
    }

    @Test
    fun otherAuthFailures_passThroughVerbatim() {
        val specific = UserAuthException("Could not decrypt the private key - wrong passphrase?")

        assertEquals(
            "Could not decrypt the private key - wrong passphrase?",
            describeConnectFailure(specific, key)
        )
    }

    /** An sshj upgrade that rewords the message degrades to today's behaviour rather than to a wrong claim. */
    @Test
    fun anUnrecognisedAuthMessage_isNotRewritten() {
        val rephrased = UserAuthException("No more authentication methods available")

        assertEquals(
            "No more authentication methods available",
            describeConnectFailure(rephrased, password)
        )
    }

    @Test
    fun transportFailures_gainASubject() {
        assertTrue(
            describeConnectFailure(
                ConnectException("Connection refused"),
                password
            ).contains("host and port")
        )
        assertTrue(
            describeConnectFailure(
                UnknownHostException("nope.invalid"),
                password
            ).contains("did not resolve")
        )
        assertTrue(
            describeConnectFailure(
                SocketTimeoutException("Read timed out"),
                password
            ).contains("did not respond in time")
        )
    }

    @Test
    fun anExceptionWithNoMessage_doesNotRenderNull() {
        assertEquals("Connection failed", describeConnectFailure(RuntimeException(), password))
    }

    @Test
    fun classification_followsTheException_notTheDisplayString() {
        assertEquals(FailureKind.REFUSED, classifyConnectFailure(ConnectException("x")))
        assertEquals(FailureKind.TIMED_OUT, classifyConnectFailure(SocketTimeoutException("connect timed out")))
        assertEquals(FailureKind.UNKNOWN_HOST, classifyConnectFailure(UnknownHostException("nope")))
        assertEquals(FailureKind.AUTH, classifyConnectFailure(UserAuthException("Exhausted available authentication methods")))
        assertEquals(FailureKind.AUTH, classifyConnectFailure(UserAuthException("anything else")))
        assertEquals(
            FailureKind.SIGN_REFUSED,
            classifyConnectFailure(UserAuthException("no", SignatureRefused(SignRefusal.TIMED_OUT))),
        )
        assertEquals(FailureKind.OTHER, classifyConnectFailure(RuntimeException("Connection refused")))
    }

    @Test
    fun headings_nameTheTarget() {
        assertEquals("Couldn't reach 1.1.1.1:22", failureHeading(FailureKind.TIMED_OUT, "1.1.1.1", 22))
        assertEquals("Couldn't find nas.lan", failureHeading(FailureKind.UNKNOWN_HOST, "nas.lan", 22))
        assertEquals("Couldn't sign in to nas.lan:2222", failureHeading(FailureKind.AUTH, "nas.lan", 2222))
    }

    private fun spec(vararg hops: ProxyHop) = ConnectionSpec("target", 22, "me", password, hostId = 1L, proxyHops = hops.toList())
    private val bastion = ProxyHop("bastion", 22, "jump", key, hostId = 10L)
    private val inner = ProxyHop("inner", 22, "jump", key, hostId = 11L)
    private fun at(hop: Int, step: ConnectStep) = ConnectProgressInfo(hop, step, listOf("bastion", "inner", "target"), 0)

    @Test
    fun details_areClassAndMessageOnly() {
        val info = connectFailureInfo(ConnectException("Connection refused"), spec(), null)

        assertEquals("java.net.ConnectException: Connection refused", info.details)
        assertEquals("java.lang.RuntimeException", connectFailureInfo(RuntimeException(), spec(), null).details)
    }

    @Test
    fun firstHopRefused_namesThatJumpHost() {
        val info = connectFailureInfo(ConnectException("x"), spec(bastion, inner), at(0, ConnectStep.CONNECTING))

        assertEquals("Couldn't reach jump host bastion:22", info.heading)
        assertEquals(10L, info.hostId)
    }

    @Test
    fun secondHopUnreachable_namesItAndTheHostThatCouldNotOpenTheChannel() {
        val e = OpenFailException("direct-tcpip", OpenFailException.Reason.CONNECT_FAILED, "Connect failed")
        val info = connectFailureInfo(e, spec(bastion, inner), at(1, ConnectStep.CONNECTING))

        assertEquals("Couldn't reach jump host inner:22 via bastion", info.heading)
        assertEquals(FailureKind.REFUSED, info.kind)
        assertEquals(11L, info.hostId)
        assertTrue(info.body.contains("jump host"))
    }

    @Test
    fun targetUnreachableBehindWorkingJumpHosts_namesTheTargetViaTheLastOne() {
        val info = connectFailureInfo(ConnectException("x"), spec(bastion, inner), at(2, ConnectStep.CONNECTING))

        assertEquals("Couldn't reach target:22 via inner", info.heading)
        assertEquals(null, info.hostId)
    }

    @Test
    fun targetAuthFailure_isNotBlamedOnAJumpHost() {
        val e = UserAuthException("Exhausted available authentication methods")
        val info = connectFailureInfo(e, spec(bastion), at(1, ConnectStep.SIGNING_IN))

        assertEquals("Couldn't sign in to target:22", info.heading)
        assertTrue(info.body.contains("username or password"))
        assertEquals(null, info.hostId)
    }

    @Test
    fun wording_followsTheFailedHopsAuthMethod() {
        val e = UserAuthException("Exhausted available authentication methods")

        assertTrue(describeConnectFailure(e, spec(bastion), at(0, ConnectStep.SIGNING_IN)).contains("username or key"))
        assertTrue(describeConnectFailure(e, spec(bastion), at(1, ConnectStep.SIGNING_IN)).contains("username or password"))
        assertEquals(
            FailureKind.SIGN_REFUSED,
            connectFailureInfo(
                UserAuthException("no", SignatureRefused(SignRefusal.DECLINED)),
                spec(bastion),
                at(0, ConnectStep.SIGNING_IN),
            ).kind,
        )
    }

    @Test
    fun panelBody_doesNotRepeatTheHeading() {
        val info = connectFailureInfo(ConnectException("x"), spec(), null)

        assertEquals("Nothing is listening on that port.", info.body)
    }

    @Test
    fun refusedSessionChannel_isNotBlamedOnAJumpHost() {
        val e = OpenFailException("session", OpenFailException.Reason.ADMINISTRATIVELY_PROHIBITED, "no")
        val direct = connectFailureInfo(e, spec(), at(0, ConnectStep.OPENING_SHELL).copy(hop = 0))
        assertEquals(FailureKind.SESSION_REFUSED, direct.kind)
        assertEquals("Couldn't open a shell on target:22", direct.heading)
        assertEquals("Signed in, but the server refused a session.", direct.body)

        val chained = connectFailureInfo(e, spec(bastion, inner), at(2, ConnectStep.OPENING_SHELL))
        assertEquals("Couldn't open a shell on target:22", chained.heading)
        assertEquals(null, chained.hostId)
    }

    @Test
    fun noRouteToHost_isUnreachableNotRefused() {
        val android = ConnectException("failed to connect to /10.0.0.9 (port 22): isConnected failed: EHOSTUNREACH (No route to host)")
        val net = ConnectException("x").apply { initCause(java.net.NoRouteToHostException("Network is unreachable")) }
        for (e in listOf(android, net, java.net.NoRouteToHostException("nope"))) {
            val info = connectFailureInfo(e, spec(), at(2, ConnectStep.CONNECTING).copy(hop = 0))
            assertEquals(FailureKind.NO_ROUTE, info.kind)
            assertEquals("No route to it. It may be off or on another network.", info.body)
        }
        assertEquals(FailureKind.REFUSED, classifyConnectFailure(ConnectException("Connection refused")))
        assertEquals(
            "Could not reach the server - nothing accepted a connection on that host and port.",
            describeConnectFailure(android, password),
        )
    }

    @Test
    fun blockedLocalNetwork_isSaidInsteadOfBlamingTheServer() {
        val timeout = SocketTimeoutException("connect timed out")
        for (e in listOf(timeout, java.net.NoRouteToHostException("nope"))) {
            val info = connectFailureInfo(e, spec(), null, localNetworkBlocked = true)
            assertTrue(info.localNetworkBlocked)
            assertEquals(
                "Android is blocking Shellwave from your local network. " +
                    "Allow \"Nearby devices\" in the app's permissions, then retry.",
                info.body,
            )
        }
        assertTrue(connectFailureInfo(timeout, spec(bastion), at(0, ConnectStep.CONNECTING), true).localNetworkBlocked)
        assertFalse(connectFailureInfo(timeout, spec(), null).localNetworkBlocked)
    }

    @Test
    fun blockedLocalNetwork_isNotBlamedForOtherFailuresOrPastTheFirstHop() {
        val timeout = SocketTimeoutException("x")
        val channel = OpenFailException("direct-tcpip", OpenFailException.Reason.CONNECT_FAILED, "no")
        listOf(
            connectFailureInfo(ConnectException("Connection refused"), spec(), null, true),
            connectFailureInfo(channel, spec(bastion), at(1, ConnectStep.CONNECTING), true),
            connectFailureInfo(timeout, spec(bastion), at(1, ConnectStep.CONNECTING), true),
            connectFailureInfo(timeout, spec(bastion), at(1, ConnectStep.SIGNING_IN), true),
        ).forEach { assertFalse(it.heading, it.localNetworkBlocked) }
    }

    @Test
    fun needsUserAction_onlyForFailuresARetryCannotFix() {
        fun exhausted(cause: Throwable) = UserAuthException("Exhausted available authentication methods", UserAuthException(cause))

        assertTrue(needsUserAction(UserAuthException("Exhausted available authentication methods", UserAuthException("password auth failed"))))
        assertTrue(needsUserAction(exhausted(java.io.IOException("could not decrypt key"))))
        assertTrue(needsUserAction(TransportException(DisconnectReason.HOST_KEY_NOT_VERIFIABLE, "Could not verify")))

        // OpenSSH sends MaxAuthTries as a PROTOCOL_ERROR disconnect, told apart only by its message.
        assertTrue(needsUserAction(exhausted(TransportException(DisconnectReason.PROTOCOL_ERROR, "Too many authentication failures"))))
        assertTrue(needsUserAction(TransportException(DisconnectReason.NO_MORE_AUTH_METHODS_AVAILABLE, "no more")))

        assertFalse(needsUserAction(TransportException(DisconnectReason.CONNECTION_LOST, "gone")))
        assertFalse(needsUserAction(exhausted(TransportException("Broken transport; encountered EOF"))))
        assertFalse(needsUserAction(exhausted(java.net.SocketException("Connection reset"))))
        assertFalse(needsUserAction(exhausted(java.util.concurrent.TimeoutException("Timeout expired"))))
        assertFalse(needsUserAction(exhausted(NullPointerException())))
        assertFalse(needsUserAction(SocketTimeoutException()))
        assertFalse(needsUserAction(ConnectException("Connection refused")))
        assertFalse(needsUserAction(UserAuthException("no", SignatureRefused(SignRefusal.NO_SCREEN))))
    }
}
