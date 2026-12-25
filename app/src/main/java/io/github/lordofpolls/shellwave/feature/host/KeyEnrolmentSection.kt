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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import io.github.lordofpolls.shellwave.core.crypto.CredentialVault
import io.github.lordofpolls.shellwave.core.db.dao.CredentialDao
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
 * Two separate button presses and not one combined action. Pushing a key only
 * ever adds to the server; switching the saved host over to authenticate with it is a real
 * change to how the host is reached next time. Someone who only wanted the key on the server should
 * not be forced to repoint the saved host too.
 *
 * A key is saved to the Keys tab as soon as the push succeeds, not on the second press: its public
 * half is already on the server, so losing the private one to a rotation would strand it there.
 */
@Composable
fun KeyEnrolmentSection(
    host: HostEntity,
    credentialVault: CredentialVault,
    hostDao: HostDao,
    credentialDao: CredentialDao,
    keyEnrolment: KeyEnrolment,
    activity: FragmentActivity,
) {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var hardware by rememberSaveable { mutableStateOf(true) }
    var storedKeyId by rememberSaveable { mutableStateOf<Long?>(null) }
    var result by rememberSaveable { mutableStateOf<String?>(null) }
    var failed by rememberSaveable { mutableStateOf(false) }
    var switched by rememberSaveable { mutableStateOf(false) }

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
                    storedKeyId = null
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
                                    host.allowLegacyAlgorithms,
                                )
                            result = outcome.message
                            failed = !outcome.success
                            if (outcome.success) {
                                val alias = hardwareAlias
                                withContext(NonCancellable) {
                                    if (alias != null) {
                                        handedToVault = true
                                        storedKeyId = credentialVault.storeHardwareKey(alias, publicKeyLine, label)
                                    } else if (softwareKey != null) {
                                        storedKeyId = credentialVault.storePrivateKey(
                                            softwareKey.privateKeyPem,
                                            null,
                                            publicKeyLine,
                                            label,
                                            requireBiometric = false,
                                            activity,
                                        )
                                    }
                                }
                                result = "${outcome.message} Saved to the Keys tab."
                            }
                        } catch (e: Exception) {
                            // Keeps "Key installed" in view when only saving it failed.
                            result = listOfNotNull(result, e.message ?: "Key enrolment failed").joinToString(" ")
                            failed = true
                        } finally {
                            hardwareAlias?.let { if (!handedToVault) runCatching { deleteHardwareKey(it) } }
                            busy = false
                        }
                    }
                },
            ) { Text("Push new key to host") }

            val keyId = storedKeyId
            if (keyId != null && !switched) {
                Button(
                    enabled = !busy,
                    onClick = {
                        busy = true
                        scope.launch {
                            try {
                                switchHostCredential(host.id, keyId, hostDao, credentialDao)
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
