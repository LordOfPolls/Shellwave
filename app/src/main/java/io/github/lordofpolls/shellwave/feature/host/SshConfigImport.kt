package io.github.lordofpolls.shellwave.feature.host

import io.github.lordofpolls.shellwave.core.db.dao.HostDao
import io.github.lordofpolls.shellwave.core.db.entities.HostEntity

/** One ticked `Host` entry. A null [storeCredential] means no usable credential was chosen. */
internal class SshImportEntry(
    val alias: String,
    val hostname: String,
    val port: Int,
    val username: String,
    val proxyJump: String?,
    val storeCredential: (suspend () -> Long?)?,
)

/**
 * Two passes, because `ProxyJump` can forward-reference an entry defined later in the file: the
 * referenced host's new row id is not known until its own insert has happened. Only hosts this batch
 * created are linked; an alias matching an earlier import is reported and not silently resolved
 * against an unrelated row.
 *
 * All or nothing: a throw leaves neither hosts nor the credentials sealed for them.
 */
internal suspend fun importSshEntries(entries: List<SshImportEntry>, hostDao: HostDao): List<String> {
    val summary = mutableListOf<String>()
    hostDao.inTransaction {
        val imported = mutableListOf<Pair<SshImportEntry, Long>>()
        for (entry in entries) {
            val credentialId = entry.storeCredential?.invoke()
            if (credentialId == null) {
                summary += "${entry.alias}: skipped - no credential chosen"
                continue
            }
            val newId =
                hostDao.insert(
                    HostEntity(
                        label = entry.alias,
                        hostname = entry.hostname,
                        port = entry.port,
                        username = entry.username,
                        credentialId = credentialId,
                        lastConnectedAt = null,
                        createdAt = System.currentTimeMillis(),
                    ),
                )
            imported += entry to newId
            summary += "${entry.alias}: imported"
        }
        val newIds = imported.associate { (entry, id) -> entry.alias to id }
        for ((entry, newId) in imported) {
            val jumpAlias = entry.proxyJump ?: continue
            val jumpId = newIds[jumpAlias]
            if (jumpId == null) {
                summary += "${entry.alias}: jump host \"$jumpAlias\" wasn't imported, so it will connect directly."
                continue
            }
            hostDao.getById(newId)?.let { hostDao.update(it.copy(proxyJumpHostId = jumpId)) }
        }
    }
    return summary
}
