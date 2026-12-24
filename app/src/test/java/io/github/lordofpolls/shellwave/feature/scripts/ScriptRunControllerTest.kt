package io.github.lordofpolls.shellwave.feature.scripts

import android.content.ContextWrapper
import androidx.fragment.app.FragmentActivity
import io.github.lordofpolls.shellwave.core.crypto.BiometricGate
import io.github.lordofpolls.shellwave.core.crypto.CredentialVault
import io.github.lordofpolls.shellwave.core.crypto.VaultCrypto
import io.github.lordofpolls.shellwave.core.db.dao.HostDao
import io.github.lordofpolls.shellwave.core.db.entities.HostEntity
import io.github.lordofpolls.shellwave.core.db.entities.ScriptEntity
import io.github.lordofpolls.shellwave.ssh.AuthMethod
import io.github.lordofpolls.shellwave.ssh.HostVerificationGate
import io.github.lordofpolls.shellwave.ssh.KeyboardInteractiveGate
import io.github.lordofpolls.shellwave.ssh.ScriptRunner
import io.github.lordofpolls.shellwave.ssh.SessionManager
import io.github.lordofpolls.shellwave.ssh.SignatureGate
import io.github.lordofpolls.shellwave.service.SessionAlerts
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.lang.reflect.Proxy

private inline fun <reified T : Any> stub(crossinline answer: (String) -> Any? = { error("$it not used") }): T =
    Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, _ -> answer(method.name) } as T

private class LockedVault :
    CredentialVault(VaultCrypto(), stub(), BiometricGate(), KeyboardInteractiveGate(), SignatureGate()) {
    override suspend fun resolve(credentialId: Long, activity: FragmentActivity?, trigger: TriggerAuth?): AuthMethod =
        error("locked")
}

class ScriptRunControllerTest {
    private val host = HostEntity(
        id = 1, label = null, hostname = "example.invalid", port = 22, username = "user",
        credentialId = 1, lastConnectedAt = null, createdAt = 0,
    )

    private fun run(savedHost: HostEntity?): ScriptRunController {
        val context = ContextWrapper(null)
        val hostDao = stub<HostDao> { savedHost }
        val controller = ScriptRunController(
            CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            hostDao,
            LockedVault(),
            ScriptRunner(context, HostVerificationGate(), KeyboardInteractiveGate()),
            stub(),
            SessionManager(
                context, hostDao, stub(), stub(), stub(),
                HostVerificationGate(), KeyboardInteractiveGate(), SessionAlerts(context),
            ),
        )
        val script = ScriptEntity(
            id = 1, name = "s", icon = null, color = null, targetHostId = 1, snippet = "true", mode = "CAPTURE",
            disconnectAfter = false, paramsJson = "", confirmBeforeRun = true, createdAt = 0,
        )
        controller.request(script)
        controller.confirmRun(script, emptyMap(), controller.pendingRequestId)
        return controller
    }

    @Test
    fun `a failed unlock ends the running state and says why`() {
        val controller = run(host)

        assertNull(controller.captureUiState)
        assertEquals("locked", controller.error)
    }

    @Test
    fun `a missing host is reported`() {
        val controller = run(null)

        assertNull(controller.captureUiState)
        assertEquals(
            "The host this script targets no longer exists. Edit the script and pick another.",
            controller.error,
        )
    }
}
