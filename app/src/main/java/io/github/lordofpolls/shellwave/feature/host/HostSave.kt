package io.github.lordofpolls.shellwave.feature.host

import io.github.lordofpolls.shellwave.core.db.dao.ColorSchemeDao
import io.github.lordofpolls.shellwave.core.db.dao.CredentialDao
import io.github.lordofpolls.shellwave.core.db.dao.HostDao
import io.github.lordofpolls.shellwave.core.db.dao.TerminalProfileDao
import io.github.lordofpolls.shellwave.core.db.entities.ColorSchemeEntity
import io.github.lordofpolls.shellwave.core.db.entities.HostEntity
import io.github.lordofpolls.shellwave.core.db.entities.TerminalProfileEntity
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/**
 * A null [profile] or [scheme] means no override; id 0 means one that isn't stored yet. [host]'s own override ids are ignored.
 */
internal suspend fun saveHost(
    host: HostEntity,
    profile: TerminalProfileEntity?,
    scheme: ColorSchemeEntity?,
    hostDao: HostDao,
    terminalProfileDao: TerminalProfileDao,
    colorSchemeDao: ColorSchemeDao,
    credentialDao: CredentialDao,
    /** [host]'s credential was sealed for this save, so a failed save must not leave it behind. */
    newCredential: Boolean = false,
) = try {
    hostDao.inTransaction {
        val previous = if (host.id == 0L) null else hostDao.getById(host.id)
        val profileId =
            profile?.let {
                val id = if (it.id == 0L) terminalProfileDao.insertOverride().id else it.id
                terminalProfileDao.update(it.copy(id = id))
                id
            }
        val schemeId =
            scheme?.let {
                val id = if (it.id == 0L) colorSchemeDao.insertOverride().id else it.id
                colorSchemeDao.update(it.copy(id = id))
                id
            }
        val saved = host.copy(terminalProfileId = profileId, colorSchemeId = schemeId)
        if (host.id == 0L) hostDao.insert(saved) else hostDao.update(saved)

        previous?.terminalProfileId?.takeIf { it != profileId }?.let { hostDao.deleteUnusedTerminalProfile(it) }
        previous?.colorSchemeId?.takeIf { it != schemeId }?.let { hostDao.deleteUnusedColorScheme(it) }
        previous?.credentialId?.takeIf { it != saved.credentialId }?.let {
            deleteUnusedCredential(it, hostDao, credentialDao)
        }
    }
} catch (e: Throwable) {
    if (newCredential) {
        withContext(NonCancellable) {
            runCatching { deleteUnusedCredential(host.credentialId, hostDao, credentialDao) }
        }
    }
    throw e
}

/** Reads the row afresh, so a stale snapshot can't undo changes made since it was taken. */
internal suspend fun switchHostCredential(
    hostId: Long,
    credentialId: Long,
    hostDao: HostDao,
    credentialDao: CredentialDao,
) = hostDao.inTransaction {
    val current = hostDao.getById(hostId) ?: error("This host was deleted")
    hostDao.update(current.copy(credentialId = credentialId))
    if (current.credentialId != credentialId) {
        deleteUnusedCredential(current.credentialId, hostDao, credentialDao)
    }
}

// Unsaved override edits have to survive recreation, and Room entities can't go in a Bundle.
internal fun TerminalProfileEntity.toDraft(): List<Any?> =
    listOf(
        id, name, fontFamily, customFontUri, fontSizeSp, lineHeightMultiplier,
        cursorStyle, cursorBlink, scrollbackLines,
    )

internal fun terminalProfileFromDraft(draft: List<Any?>) =
    TerminalProfileEntity(
        id = draft[0] as Long,
        name = draft[1] as String,
        fontFamily = draft[2] as String,
        customFontUri = draft[3] as String?,
        fontSizeSp = draft[4] as Float,
        lineHeightMultiplier = draft[5] as Float,
        cursorStyle = draft[6] as String,
        cursorBlink = draft[7] as Boolean,
        scrollbackLines = draft[8] as Int,
    )

internal fun ColorSchemeEntity.toDraft(): List<Any?> =
    listOf(id, name, isBuiltIn, background, foreground, cursor, selection, ansiColorsCsv)

internal fun colorSchemeFromDraft(draft: List<Any?>) =
    ColorSchemeEntity(
        id = draft[0] as Long,
        name = draft[1] as String,
        isBuiltIn = draft[2] as Boolean,
        background = draft[3] as Int,
        foreground = draft[4] as Int,
        cursor = draft[5] as Int,
        selection = draft[6] as Int,
        ansiColorsCsv = draft[7] as String,
    )
