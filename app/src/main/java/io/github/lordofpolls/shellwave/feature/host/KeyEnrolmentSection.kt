package io.github.lordofpolls.shellwave.feature.host

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import io.github.lordofpolls.shellwave.core.crypto.CredentialVault
import io.github.lordofpolls.shellwave.core.db.dao.HostDao
import io.github.lordofpolls.shellwave.core.db.entities.HostEntity
import io.github.lordofpolls.shellwave.feature.settings.SettingsSwitch
import io.github.lordofpolls.shellwave.ssh.GeneratedKey
import io.github.lordofpolls.shellwave.ssh.GeneratedKeyAlgorithm
import io.github.lordofpolls.shellwave.ssh.HardwareKeyResult
import io.github.lordofpolls.shellwave.ssh.KeyEnrolment
import io.github.lordofpolls.shellwave.ssh.deleteHardwareKey
import io.github.lordofpolls.shellwave.ssh.generateHardwareKey
import io.github.lordofpolls.shellwave.ssh.generateKeyPair
import io.github.lordofpolls.shellwave.ssh.resolveProxyHops
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Only shown for an already-saved host: enrolment needs an already-authenticated session to install
 * into, which a not-yet-saved host doesn't have.
 *
 * Two separate button presses and not one combined action. Generating a key and pushing it is
 * idempotent and safe to redo; switching the saved host over to authenticate with it is a real
 * change to how the host is reached next time. Someone who only wanted the key on the server should
 * not be forced to repoint the saved host too.
 *
 * A hardware key is saved to the Keys tab as soon as the push succeeds, not on the second press: it
 * already exists in Keystore and on the server, so holding it unsaved would only leak the alias.
 */
@Composable
fun KeyEnrolmentSection(
    host: HostEntity,
    credentialVault: CredentialVault,
    hostDao: HostDao,
    keyEnrolment: KeyEnrolment,
    activity: FragmentActivity,
) {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var hardware by remember { mutableStateOf(true) }
    var pushedKey by remember { mutableStateOf<GeneratedKey?>(null) }
    var storedHardwareKeyId by remember { mutableStateOf<Long?>(null) }
    var result by remember { mutableStateOf<String?>(null) }
    var failed by remember { mutableStateOf(false) }
    var switched by remember { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            "Generates a key on this device and installs it in this host's authorized_keys. You can " +
                    "then switch this host to sign in with it.",
            style = MaterialTheme.typography.bodySmall,
        )
        SettingsSwitch(
            title = "Keep in secure hardware",
            description = if (hardware) "Can't be exported or moved to another phone." else null,
            checked = hardware,
            onCheckedChange = { hardware = it },
            enabled = !busy,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                enabled = !busy,
                onClick = {
                    busy = true
                    result = null
                    switched = false
                    pushedKey = null
                    storedHardwareKeyId = null
                    scope.launch {
                        val label = hostKeyLabel(host.label)
                        var hardwareAlias: String? = null
                        var handedToVault = false
                        try {
                            val authMethod = credentialVault.resolve(host.credentialId, activity)
                            val hops = resolveProxyHops(host, hostDao, credentialVault, activity)
                            val softwareKey: GeneratedKey?
                            val publicKeyLine: String
                            if (hardware) {
                                when (val generated = withContext(Dispatchers.Default) { generateHardwareKey(label) }) {
                                    is HardwareKeyResult.Created -> {
                                        hardwareAlias = generated.alias
                                        publicKeyLine = generated.publicKeyLine
                                        softwareKey = null
                                    }
                                    HardwareKeyResult.NotInHardware -> {
                                        result = "This phone can't keep SSH keys in secure hardware. Turn off " +
                                                "\"Keep in secure hardware\" to push a normal key instead."
                                        failed = true
                                        return@launch
                                    }
                                }
                            } else {
                                softwareKey = generateKeyPair(GeneratedKeyAlgorithm.ED25519, label)
                                publicKeyLine = softwareKey.publicKeyLine
                            }
                            val outcome =
                                keyEnrolment.enroll(
                                    "Key enrolment: ${host.username}@${host.hostname}",
                                    host.hostname,
                                    host.port,
                                    host.username,
                                    authMethod,
                                    publicKeyLine,
                                    hops,
                                )
                            result = outcome.message
                            failed = !outcome.success
                            if (outcome.success) {
                                val alias = hardwareAlias
                                if (alias != null) {
                                    handedToVault = true
                                    storedHardwareKeyId = withContext(NonCancellable) {
                                        credentialVault.storeHardwareKey(alias, publicKeyLine, label)
                                    }
                                    result = "${outcome.message} Saved to the Keys tab."
                                } else {
                                    pushedKey = softwareKey
                                }
                            }
                        } catch (e: Exception) {
                            result = e.message ?: "Key enrolment failed"
                            failed = true
                        } finally {
                            hardwareAlias?.let { if (!handedToVault) runCatching { deleteHardwareKey(it) } }
                            busy = false
                        }
                    }
                },
            ) { Text("Push new key to host") }

            if ((pushedKey != null || storedHardwareKeyId != null) && !switched) {
                Button(
                    enabled = !busy,
                    onClick = {
                        val key = pushedKey
                        val hardwareKeyId = storedHardwareKeyId
                        if (key == null && hardwareKeyId == null) return@Button
                        busy = true
                        scope.launch {
                            try {
                                val credentialId = hardwareKeyId ?: credentialVault.storePrivateKey(
                                    key!!.privateKeyPem,
                                    null,
                                    key.publicKeyLine,
                                    hostKeyLabel(host.label),
                                    requireBiometric = false,
                                    activity
                                )
                                hostDao.update(host.copy(credentialId = credentialId))
                                switched = true
                                result = "Key installed and this host now signs in with it."
                                failed = false
                            } catch (e: Exception) {
                                result = e.message ?: "Could not switch this host to the new key"
                                failed = true
                            } finally {
                                busy = false
                            }
                        }
                    },
                ) { Text("Use this key for this host") }
            }
        }
        result?.let {
            Text(
                it,
                style = MaterialTheme.typography.bodySmall,
                color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
            )
        }
    }
}
