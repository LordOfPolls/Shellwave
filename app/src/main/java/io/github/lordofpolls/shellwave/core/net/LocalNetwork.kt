package io.github.lordofpolls.shellwave.core.net

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import io.github.lordofpolls.shellwave.core.util.PermissionGate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.InetAddress

private val IPV4 = Regex("""(\d{1,3})\.(\d{1,3})\.\d{1,3}\.\d{1,3}""")
private val LOCAL_SUFFIXES = listOf(".local", ".lan", ".home", ".internal", ".home.arpa")

/** Judged from the text alone, without DNS, so it is safe on the main thread. Loopback is not local. */
fun looksLocal(host: String): Boolean {
    val name = host.trim().removePrefix("[").removeSuffix("]").substringBefore('%').removeSuffix(".").lowercase()
    IPV4.matchEntire(name.removePrefix("::ffff:"))?.let { match ->
        val (a, b) = match.destructured.toList().map(String::toInt)
        return a == 10 || (a == 172 && b in 16..31) || (a == 192 && b == 168) ||
            (a == 169 && b == 254) || (a == 100 && b in 64..127)
    }
    if (':' in name) {
        val first = name.substringBefore(':').toIntOrNull(16) ?: return false
        return first and 0xffc0 == 0xfe80 || first and 0xfe00 == 0xfc00
    }
    if (name.isEmpty() || name == "localhost") return false
    return '.' !in name || LOCAL_SUFFIXES.any(name::endsWith)
}

/** [looksLocal], or a name that resolves to such an address. */
suspend fun resolvesLocal(host: String): Boolean =
    looksLocal(host) || withContext(Dispatchers.IO) {
        runCatching { InetAddress.getAllByName(host).any { looksLocal(it.hostAddress.orEmpty()) } }
            .getOrDefault(false)
    }

/** Android 17's local network protection is in force and the grant is missing. */
fun localNetworkBlocked(context: Context): Boolean =
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.CINNAMON_BUN &&
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_LOCAL_NETWORK) !=
        PackageManager.PERMISSION_GRANTED

/**
 * Only for something the user just started in the app: background triggers must never prompt. A null
 * [host] is traffic that is local by nature. The caller carries on whatever the answer, since
 * [looksLocal] is a guess.
 */
suspend fun askForLocalNetwork(context: Context, host: String?) {
    if (localNetworkBlocked(context) && (host == null || looksLocal(host))) {
        PermissionGate.request(Manifest.permission.ACCESS_LOCAL_NETWORK)
    }
}
