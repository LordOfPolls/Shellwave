package io.github.lordofpolls.shellwave.ssh

import net.schmizz.sshj.common.Buffer
import io.github.lordofpolls.shellwave.core.db.entities.HostEntity
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.KeyPairGenerator

class AgentKeyResolutionTest {
    // The cert-form blob starts with the `-cert-v01@openssh.com` type, which the agent refuses to sign,
    // so the blob has to be the bare key's even when a valid certificate is stored beside it.
    @Test
    fun certificateIsIgnoredAndBlobIsTheBareKey() {
        val generated = generateKeyPair(GeneratedKeyAlgorithm.ECDSA_P256)
        val ca = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
        val certificate = KeyImportCertificateTest().signCertificate(
            generated.publicKeyLine,
            opensshPublicKeyLine(ca.public),
            ca.private,
        )

        val key = agentKeyFrom(AuthMethod.PrivateKey(generated.privateKeyPem, null, certificate), "laptop")

        val expected = Buffer.PlainBuffer().putPublicKey(parsePublicKeyLine(generated.publicKeyLine)!!).compactData
        assertArrayEquals(expected, key.blob)
        assertEquals("ecdsa-sha2-nistp256", Buffer.PlainBuffer(key.blob).readString())
        assertEquals("laptop", key.label)
    }

    private fun key(id: Long?): AgentKey {
        val pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
        return AgentKey(pair.private, pair.public, "k", credentialId = id)
    }

    @Test
    fun retainedAgentKeys_keepsOnlyConsentedKeysTheHostStillOffers() {
        val consented = listOf(key(1), key(2), key(null))
        assertEquals(listOf(2L), retainedAgentKeys(consented, setOf(2L, 3L)).map { it.credentialId })
        assertEquals(emptyList<AgentKey>(), retainedAgentKeys(consented, emptySet()))
    }

    private fun spec(host: String = "a", port: Int = 22, user: String = "u", vararg hops: ProxyHop) =
        ConnectionSpec(host, port, user, AuthMethod.Password("x"), 1L, proxyHops = hops.toList())

    private fun hop(host: String) = ProxyHop(host, 22, "u", AuthMethod.Password("x"))

    @Test
    fun sameDestination_isTheWholeRouteAndNotTheCredential() {
        assertTrue(sameDestination(spec(), spec().copy(authMethod = AuthMethod.Password("changed"))))
        assertFalse(sameDestination(spec(), spec(host = "b")))
        assertFalse(sameDestination(spec(), spec(port = 2222)))
        assertFalse(sameDestination(spec(), spec(user = "root")))
        assertFalse(sameDestination(spec(hops = arrayOf(hop("j1"))), spec(hops = arrayOf(hop("j2")))))
        assertFalse(sameDestination(spec(), spec(hops = arrayOf(hop("j1")))))
    }

    @Test
    fun dials_isFalseOnceTheHostsAddressWasEdited() {
        val host = HostEntity(
            label = null, hostname = "a", port = 22, username = "u", credentialId = 1L, lastConnectedAt = null, createdAt = 0L,
        )
        assertTrue(spec().dials(host))
        assertFalse(spec().dials(host.copy(hostname = "b")))
        assertFalse(spec().dials(host.copy(port = 2222)))
        assertFalse(spec().dials(host.copy(username = "root")))
    }
}
