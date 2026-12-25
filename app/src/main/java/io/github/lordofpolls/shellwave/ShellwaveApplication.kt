package io.github.lordofpolls.shellwave

import android.app.Application
import android.util.Log
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.lifecycleScope
import dagger.hilt.android.HiltAndroidApp
import io.github.lordofpolls.shellwave.core.db.dao.ColorSchemeDao
import io.github.lordofpolls.shellwave.core.db.dao.CredentialDao
import io.github.lordofpolls.shellwave.core.db.dao.TerminalProfileDao
import io.github.lordofpolls.shellwave.core.net.HostReachabilityProbe
import io.github.lordofpolls.shellwave.ssh.sweepOrphanedHardwareKeys
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.bouncycastle.jce.provider.BouncyCastleProvider
import java.security.Security
import javax.inject.Inject

private const val TAG = "ShellwaveApplication"

/**
 * Android ships a stripped-down "BC" security provider. sshj needs the full BouncyCastle
 * implementation, so it must be swapped in before any sshj call is made: this is the single most
 * common way sshj-on-Android goes wrong.
 *
 * Also where `HostReachabilityProbe` is bound to the process lifecycle. It has to be here and not
 * in an activity or a composable: `ProcessLifecycleOwner` is the only observer that distinguishes
 * "the user left the app" from "the screen rotated", and probing must stop for the first and
 * survive the second.
 */
@HiltAndroidApp
class ShellwaveApplication : Application() {

    @Inject
    lateinit var reachabilityProbe: HostReachabilityProbe

    @Inject
    lateinit var credentialDao: CredentialDao

    @Inject
    lateinit var terminalProfileDao: TerminalProfileDao

    @Inject
    lateinit var colorSchemeDao: ColorSchemeDao

    override fun onCreate() {
        val startedAt = System.currentTimeMillis()
        super.onCreate()
        Security.removeProvider("BC")
        Security.insertProviderAt(BouncyCastleProvider(), 1)

        ProcessLifecycleOwner.get().lifecycle.addObserver(
            object : DefaultLifecycleObserver {
                override fun onStart(owner: LifecycleOwner) {
                    reachabilityProbe.start()
                }

                override fun onStop(owner: LifecycleOwner) {
                    reachabilityProbe.stop()
                }
            },
        )

        ProcessLifecycleOwner.get().lifecycleScope.launch(Dispatchers.IO) {
            runCatching {
                val referenced = credentialDao.observeAll().first()
                    .mapNotNull { it.keystoreAlias }
                    .toSet()
                sweepOrphanedHardwareKeys(referenced, startedAt)
            }
            runCatching { credentialDao.deleteUnusedPasswords(startedAt) }
                .onFailure { Log.w(TAG, "failed to remove passwords no host uses", it) }
            runCatching { terminalProfileDao.detachDefaultFromHosts() }
                .onFailure { Log.w(TAG, "failed to detach hosts from the default profile", it) }
            runCatching { colorSchemeDao.detachDefaultFromHosts() }
                .onFailure { Log.w(TAG, "failed to detach hosts from the default colour scheme", it) }
        }
    }
}
