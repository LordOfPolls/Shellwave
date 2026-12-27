package io.github.lordofpolls.shellwave.ssh

import io.github.lordofpolls.shellwave.core.crypto.BiometricGate
import io.github.lordofpolls.shellwave.core.crypto.CredentialType
import io.github.lordofpolls.shellwave.core.crypto.CredentialVault
import io.github.lordofpolls.shellwave.core.crypto.MissingSecretException
import io.github.lordofpolls.shellwave.core.crypto.VaultCrypto
import io.github.lordofpolls.shellwave.core.db.dao.CredentialDao
import io.github.lordofpolls.shellwave.core.db.dao.HostDao
import io.github.lordofpolls.shellwave.core.db.entities.CredentialEntity
import io.github.lordofpolls.shellwave.core.db.entities.HostEntity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.lang.reflect.Proxy

class MissingSecretPromptTest {
    private fun host(id: Long, credentialId: Long, jump: Long? = null, label: String? = null) = HostEntity(
        id = id,
        label = label,
        hostname = "host$id",
        port = 22,
        username = "u",
        credentialId = credentialId,
        lastConnectedAt = null,
        createdAt = 0,
        proxyJumpHostId = jump,
    )

    private fun password(id: Long, sealed: Boolean) = CredentialEntity(
        id = id,
        type = "PASSWORD",
        label = "login $id",
        keystoreAlias = "vault_default".takeIf { sealed },
        secretIv = byteArrayOf(1).takeIf { sealed },
        secretCiphertext = byteArrayOf(2).takeIf { sealed },
        passphraseIv = null,
        passphraseCiphertext = null,
        publicKeyText = null,
        createdAt = 0,
    )

    private inline fun <reified T> byId(crossinline find: (Long) -> Any?): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, args ->
            if (method.name == "getById") find(args[0] as Long) else error("called ${method.name}")
        } as T

    /** A sealed row would need the Keystore, so a jump host case stubs the target's resolve. */
    private fun vault(vararg rows: CredentialEntity, resolvable: Long? = null): CredentialVault {
        val dao = byId<CredentialDao> { id -> rows.firstOrNull { it.id == id } }
        return object : CredentialVault(VaultCrypto(), dao, BiometricGate(), KeyboardInteractiveGate(), SignatureGate()) {
            override suspend fun resolve(
                credentialId: Long,
                activity: androidx.fragment.app.FragmentActivity?,
                trigger: TriggerAuth?,
            ): AuthMethod =
                if (credentialId == resolvable) AuthMethod.Password("p")
                else super.resolve(credentialId, activity, trigger)
        }
    }

    @Test
    fun theExceptionNamesTheTargetsCredential() {
        val target = host(2, credentialId = 20, label = "web")
        val hostDao = byId<HostDao> { null }

        val missing = assertThrows(MissingSecretException::class.java) {
            runBlocking { resolveConnectionSpec(target, hostDao, vault(password(20, sealed = false)), activity = null) }
        }

        assertEquals(Triple(20L, CredentialType.PASSWORD, "login 20"), Triple(missing.credentialId, missing.type, missing.label))
        assertEquals(target, runBlocking { hostUsingCredential(target, hostDao, missing.credentialId) })
    }

    @Test
    fun aJumpHostsMissingPasswordSendsYouToTheJumpHost() {
        val jump = host(1, credentialId = 10, label = "bastion")
        val target = host(2, credentialId = 20, jump = 1)
        val hostDao = byId<HostDao> { id -> jump.takeIf { id == 1L } }
        val vault = vault(password(10, sealed = false), resolvable = 20)

        val missing = assertThrows(MissingSecretException::class.java) {
            runBlocking { resolveConnectionSpec(target, hostDao, vault, activity = null) }
        }
        val prompt = missingSecretPrompt(missing, runBlocking { hostUsingCredential(target, hostDao, missing.credentialId) })

        assertEquals(
            MissingSecretPrompt(
                "Password needed",
                "The password for bastion wasn't in the config you imported. Enter it to connect.",
                credentialId = 10,
                editHostId = 1,
            ),
            prompt,
        )
        assertEquals("Edit host", prompt.action)
    }

    @Test
    fun aMissingPasswordNamesItsHostForWhateverOnlyShowsTheMessage() {
        val jump = host(1, credentialId = 10, label = "bastion")
        val target = host(2, credentialId = 20, jump = 1)
        val hostDao = byId<HostDao> { id -> jump.takeIf { id == 1L } }

        val missing = assertThrows(MissingSecretException::class.java) {
            runBlocking {
                resolveConnectionSpec(target, hostDao, vault(password(10, sealed = false), resolvable = 20), activity = null)
            }
        }

        assertEquals("The password for bastion isn't on this phone. Edit that host and enter it.", missing.message)
    }

    @Test
    fun aBrokenJumpChainFallsBackToTheTarget() {
        val target = host(2, credentialId = 20, jump = 99)
        val hostDao = byId<HostDao> { null }

        assertEquals(target, runBlocking { hostUsingCredential(target, hostDao, 10) })
    }

    @Test
    fun keysSendYouToTheKeysScreen() {
        val host = host(1, credentialId = 10)

        val imported = missingSecretPrompt(MissingSecretException(10, CredentialType.PRIVATE_KEY, "laptop"), host)
        val hardware = missingSecretPrompt(MissingSecretException(10, CredentialType.HARDWARE_KEY, "phone"), host)

        assertEquals("Key needed", imported.title)
        assertEquals("The private key \"laptop\" isn't on this phone. Import it, or replace it with a new one.", imported.body)
        assertEquals("Key lost", hardware.title)
        assertEquals(
            "The hardware key \"phone\" was lost when Shellwave was removed or moved to another phone. " +
                "Replace it on the Keys screen.",
            hardware.body,
        )
        assertEquals("Open Keys", imported.action)
        assertEquals("Open Keys", hardware.action)
    }
}
