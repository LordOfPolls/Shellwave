package io.github.lordofpolls.shellwave.feature.session

import android.net.Uri
import android.webkit.MimeTypeMap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.lordofpolls.shellwave.ssh.SftpOp
import io.github.lordofpolls.shellwave.ssh.SshConnection
import io.github.lordofpolls.shellwave.ssh.describeSftpFailure
import io.github.lordofpolls.shellwave.ssh.expandTildeForSftp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.schmizz.sshj.sftp.Response.StatusCode
import net.schmizz.sshj.sftp.SFTPException
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

internal data class PendingDownload(
    val connection: SshConnection,
    val remotePath: String,
    val requestedAt: Long = System.currentTimeMillis(),
)

internal data class PendingBatchDownload(
    val connection: SshConnection,
    val remotePaths: List<String>,
    val skippedFolders: List<String>,
)

internal data class PendingUpload(
    val connection: SshConnection,
    val source: Uri,
    val sourceName: String,
    // Set when upload was requested from a directory the caller already knows, e.g. the SFTP
    // browser's current folder, so the destination prompt starts there instead of a bare filename.
    val initialDirectory: String? = null,
)

internal data class TransferProgress(
    val label: String,
    val bytesTransferred: Long,
    val totalBytes: Long?
)

internal data class TransferUiResult(val label: String, val success: Boolean, val message: String)

internal data class OverwriteRequest(val pending: PendingUpload, val remotePath: String)

internal data class UploadTarget(val path: String, val exists: Boolean)

/** An upload aimed at a directory lands inside it, one that can't be listed included. */
internal suspend fun resolveUploadTarget(
    typed: String,
    sourceName: String,
    exists: suspend (String) -> Result<Boolean>,
): Result<UploadTarget> {
    val path = expandTildeForSftp(typed)
    val pathExists = exists(path).getOrElse { return Result.failure(it) }
    // Only a directory has a "." entry. Any error but these says nothing about which it is, and taking
    // it for a file would ask to replace the directory, then overwrite something inside it.
    val isDirectory = pathExists && exists("${path.trimEnd('/')}/.").getOrElse { e ->
        if ((e as? SFTPException)?.statusCode !in NOT_A_DIRECTORY) return Result.failure(e)
        false
    }
    if (!isDirectory) return Result.success(UploadTarget(path, pathExists))
    val child = remoteChildPath(path, sourceName)
    return exists(child).map { UploadTarget(child, it) }
}

/**
 * Whether the save picker made this file, as opposed to the user choosing one they already had: it
 * returns either without saying which. Anything unknown counts as theirs. Compared in whole seconds,
 * all that some providers keep.
 */
internal fun isMadeByPicker(size: Long?, lastModified: Long?, requestedAt: Long): Boolean =
    size == 0L && lastModified != null && lastModified / 1000 >= requestedAt / 1000

/** Runs [delete] when [download] fails or is cancelled, so no partial or empty file is left looking finished. */
internal suspend fun <T> deletingUnfinished(delete: () -> Unit, download: suspend () -> Result<T>): Result<T> {
    var finished = false
    try {
        return download().also { finished = it.isSuccess }
    } finally {
        if (!finished) withContext(NonCancellable + Dispatchers.IO) { delete() }
    }
}

private val NOT_A_DIRECTORY = setOf(StatusCode.FAILURE, StatusCode.NOT_A_DIRECTORY, StatusCode.NO_SUCH_PATH)

private const val RESTARTED = "Shellwave restarted while the picker was open, so nothing was"

/**
 * A state-holder driving a couple of `AlertDialog`s, the shape ScriptRunController uses. Reached
 * from the explicit Download/Upload actions and from the terminal's path-tap dialog, both passing
 * an already-authenticated SshConnection - there is no second credential path here.
 *
 * Overwrite is confirmed in both directions. `ACTION_CREATE_DOCUMENT` was assumed to ask "replace
 * this file?" itself; it does not: picking an existing filename returns with no system prompt, and
 * this app would have truncated it. [localOverwriteConfirm] covers that, [overwriteConfirm] the
 * remote side, which has no picker to rely on at all.
 *
 * [progress] is a [StateFlow] because `onProgress` fires from the IO thread doing the copy.
 *
 * A singleton with its own scope, so a transfer outlives the Activity and screen that started it.
 * One for the whole app: `SshConnection` holds a single active transfer, so Cancel only works if
 * there is never a second.
 */
@Singleton
internal class FileTransferController internal constructor(private val scope: CoroutineScope) {
    @Inject
    constructor() : this(CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate))

    val picker = PickerLaunch()

    var downloadPathPrompt by mutableStateOf<SshConnection?>(null)
        private set

    /** [FileTransferDialogs] launches the `CreateDocument` picker for this on each [picker] request, then reports back via [downloadDestinationPicked]. */
    var pendingDownload by mutableStateOf<PendingDownload?>(null)
        private set

    var pendingBatch by mutableStateOf<PendingBatchDownload?>(null)
        private set

    var uploadSourcePrompt by mutableStateOf<SshConnection?>(null)
        private set

    var uploadDestinationPrompt by mutableStateOf<PendingUpload?>(null)
        private set

    var overwriteConfirm by mutableStateOf<OverwriteRequest?>(null)
        private set

    /** Set when the `CreateDocument`-picked `Uri` already has content. */
    var localOverwriteConfirm by mutableStateOf<Uri?>(null)
        private set

    private val _progress = MutableStateFlow<TransferProgress?>(null)
    val progress: StateFlow<TransferProgress?> = _progress

    var result by mutableStateOf<TransferUiResult?>(null)
        private set

    var error by mutableStateOf<String?>(null)
        private set

    var readyToOpen by mutableStateOf<File?>(null)
        private set

    private var activeJob: Job? = null
    private var activeConnection: SshConnection? = null
    private var cancelledByUser = false

    fun requestDownload(connection: SshConnection) {
        downloadPathPrompt = connection
    }

    /** The remote path is already known, so this skips [downloadPathPrompt] and goes straight to the SAF destination picker. */
    fun requestDownload(connection: SshConnection, remotePath: String) {
        replacePendingPicker()
        pendingDownload = PendingDownload(connection, remotePath)
        picker.request()
    }

    fun requestBatchDownload(connection: SshConnection, remotePaths: List<String>, skippedFolders: List<String>) {
        replacePendingPicker()
        pendingBatch = PendingBatchDownload(connection, remotePaths, skippedFolders)
        picker.request()
    }

    private fun replacePendingPicker() {
        pendingDownload = null
        pendingBatch = null
        uploadSourcePrompt = null
        uploadInitialDirectory = null
        localOverwriteConfirm = null
    }

    /**
     * Files are created through the provider rather than written by name, so a name already in the
     * chosen folder gets the provider's own de-duplicated sibling instead of being overwritten.
     */
    fun batchDestinationPicked(
        tree: Uri?,
        createTarget: (tree: Uri, name: String) -> Uri?,
        deleteTarget: (Uri) -> Unit,
    ) {
        val pending = pendingBatch
        pendingBatch = null
        if (pending == null && tree != null) error = "$RESTARTED downloaded."
        if (pending == null || tree == null || refuseWhileBusy()) return
        activeConnection = pending.connection
        cancelledByUser = false
        activeJob =
            scope.launch {
                var downloaded = 0
                val failures = mutableListOf<String>()
                for (remotePath in pending.remotePaths) {
                    ensureActive()
                    val label = remotePath.substringAfterLast('/').ifEmpty { remotePath }
                    _progress.value = TransferProgress(label, 0L, null)
                    // Not cancellable: a cancel in here would lose the new file's Uri, and with it the delete.
                    val target = withContext(NonCancellable + Dispatchers.IO) { createTarget(tree, label) }
                    if (target == null) {
                        failures += "$label (couldn't create the file)"
                        continue
                    }
                    val outcome =
                        deletingUnfinished({ deleteTarget(target) }) {
                            pending.connection.downloadFile(remotePath, target) { transferred, total ->
                                _progress.value = TransferProgress(label, transferred, total.takeIf { it >= 0 })
                            }
                        }
                    outcome.fold(
                        onSuccess = { downloaded++ },
                        onFailure = { e ->
                            failures += "$label (${describeSftpFailure(e, SftpOp.Download, remotePath).removeSuffix(".")})"
                        },
                    )
                }
                _progress.value = null
                activeConnection = null
                if (cancelledByUser) return@launch
                result = TransferUiResult(
                    "Download",
                    success = failures.isEmpty() && pending.skippedFolders.isEmpty() && downloaded > 0,
                    message = batchDownloadSummary(downloaded, failures, pending.skippedFolders),
                )
            }
    }

    fun confirmDownloadPath(path: String) {
        val connection = downloadPathPrompt ?: return
        downloadPathPrompt = null
        if (path.isNotBlank()) requestDownload(connection, path.trim())
    }

    fun dismissDownloadPathPrompt() {
        downloadPathPrompt = null
    }

    /**
     * The `CreateDocument` launcher's result. [alreadyHasContent] true routes to
     * [localOverwriteConfirm] rather than starting the download, since `ACTION_CREATE_DOCUMENT` does
     * not prompt before returning an existing file's `Uri`. A null [destination] means the picker was
     * cancelled: nothing written, nothing reported. [pendingDownload] is discarded either way, so a
     * fresh tap starts over instead of re-showing a stale confirmation.
     *
     * [deleteUnfinished] is null unless the picker is known to have made a new file: one the user
     * already had is never deleted.
     */
    fun downloadDestinationPicked(
        destination: Uri?,
        alreadyHasContent: Boolean = false,
        deleteUnfinished: (() -> Unit)? = null,
    ) {
        if (pendingDownload == null && destination != null) {
            error = "$RESTARTED downloaded. The new file may be empty."
            return
        }
        if (destination != null && alreadyHasContent) {
            localOverwriteConfirm = destination
            return
        }
        val pending = pendingDownload
        pendingDownload = null
        if (pending == null || destination == null) return
        startDownload(pending.connection, pending.remotePath, destination, deleteUnfinished = deleteUnfinished)
    }

    fun confirmLocalOverwrite() {
        val destination = localOverwriteConfirm ?: return
        localOverwriteConfirm = null
        downloadDestinationPicked(destination, alreadyHasContent = false)
    }

    /** Declining leaves the file untouched - [pendingDownload] is simply discarded, same as cancelling the SAF picker itself. */
    fun dismissLocalOverwrite() {
        localOverwriteConfirm = null
        pendingDownload = null
    }

    private var uploadInitialDirectory: String? = null

    fun requestUpload(connection: SshConnection, initialDirectory: String? = null) {
        replacePendingPicker()
        uploadSourcePrompt = connection
        uploadInitialDirectory = initialDirectory
        picker.request()
    }

    /** Reads and clears [uploadSourcePrompt] itself, so the picker's result callback only has to pass what the picker returned. */
    fun uploadSourcePicked(source: Uri?, sourceName: String) {
        val connection = uploadSourcePrompt
        val initialDirectory = uploadInitialDirectory
        uploadSourcePrompt = null
        uploadInitialDirectory = null
        if (connection == null && source != null) error = "$RESTARTED uploaded."
        if (connection == null || source == null) return // cancelled the SAF picker
        uploadDestinationPrompt = PendingUpload(connection, source, sourceName, initialDirectory)
    }

    fun dismissUploadDestinationPrompt() {
        uploadDestinationPrompt = null
    }

    fun confirmUploadDestination(remotePath: String) {
        val pending = uploadDestinationPrompt ?: return
        if (remotePath.isBlank()) return
        uploadDestinationPrompt = null
        val trimmed = remotePath.trim()
        scope.launch {
            resolveUploadTarget(
                trimmed,
                pending.sourceName,
                exists = pending.connection::remoteFileExists,
            ).fold(
                onSuccess = { target ->
                    if (target.exists) {
                        overwriteConfirm = OverwriteRequest(pending, target.path)
                    } else {
                        startUpload(pending, target.path)
                    }
                },
                onFailure = { e ->
                    // Never guess: if we can't tell whether the destination already exists, refuse
                    // and not risk a silent clobber.
                    error =
                        "Couldn't check whether \"$trimmed\" already exists on the server: " +
                            "${describeSftpFailure(e, SftpOp.Stat, trimmed)}. Nothing was uploaded."
                },
            )
        }
    }

    fun confirmOverwrite() {
        val request = overwriteConfirm ?: return
        overwriteConfirm = null
        startUpload(request.pending, request.remotePath)
    }

    fun dismissOverwrite() {
        overwriteConfirm = null
    }

    fun startDownload(
        connection: SshConnection,
        remotePath: String,
        destination: Uri,
        openWhenDone: File? = null,
        deleteUnfinished: (() -> Unit)? = null,
    ) {
        if (refuseWhileBusy()) {
            deleteUnfinished?.let { scope.launch(Dispatchers.IO) { it() } }
            return
        }
        val label = remotePath.substringAfterLast('/').ifEmpty { remotePath }
        activeConnection = connection
        cancelledByUser = false
        _progress.value = TransferProgress(label, 0L, null)
        activeJob =
            scope.launch {
                val outcome =
                    deletingUnfinished({ deleteUnfinished?.invoke() }) {
                        connection.downloadFile(remotePath, destination) { transferred, total ->
                            _progress.value =
                                TransferProgress(label, transferred, total.takeIf { it >= 0 })
                        }
                    }
                if (openWhenDone != null && outcome.isSuccess && !cancelledByUser) {
                    _progress.value = null
                    activeConnection = null
                    readyToOpen = openWhenDone
                } else {
                    finish(label, "Downloaded", SftpOp.Download, remotePath, outcome)
                }
            }
    }

    private fun refuseWhileBusy(): Boolean {
        // A cancelled job can still be writing, and deletes its file when it ends: a retry onto the
        // same file must wait for that.
        if (_progress.value == null && activeJob?.isCompleted != false) return false
        error = "Another transfer is still running or stopping. Try again in a moment, or disconnect that session."
        return true
    }

    private fun startUpload(pending: PendingUpload, remotePath: String) {
        if (refuseWhileBusy()) return
        val label = remotePath.substringAfterLast('/').ifEmpty { remotePath }
        activeConnection = pending.connection
        cancelledByUser = false
        _progress.value = TransferProgress(label, 0L, null)
        activeJob =
            scope.launch {
                val outcome =
                    pending.connection.uploadFile(
                        remotePath,
                        pending.source
                    ) { transferred, total ->
                        _progress.value =
                            TransferProgress(label, transferred, total.takeIf { it >= 0 })
                    }
                finish(label, "Uploaded", SftpOp.Upload, remotePath, outcome)
            }
    }

    private fun finish(label: String, verb: String, op: SftpOp, remotePath: String, outcome: Result<Long>) {
        _progress.value = null
        activeConnection = null
        if (cancelledByUser) return // the user already dismissed this - don't pop a stale result/error over it
        outcome.fold(
            onSuccess = { bytes ->
                result = TransferUiResult(
                    label,
                    success = true,
                    message = "$verb ${formatByteCount(bytes)}"
                )
            },
            onFailure = { e ->
                val infinitive = when (op) {
                    SftpOp.Download -> "download"
                    SftpOp.Upload -> "upload"
                    else -> error("finish() is only ever called for a download or an upload")
                }
                result = TransferUiResult(
                    label,
                    success = false,
                    message = "Couldn't $infinitive \"$label\": ${describeSftpFailure(e, op, remotePath)}"
                )
            },
        )
    }

    /** Best-effort on an SCP fallback - see `SshConnection.cancelActiveTransfer`. */
    fun cancelActiveTransfer() {
        cancelledByUser = true
        activeConnection?.cancelActiveTransfer()
        activeJob?.cancel()
        activeConnection = null
        _progress.value = null
        // The copy can report once more before it notices the cancel.
        activeJob?.invokeOnCompletion { _progress.value = null }
    }

    fun takeReadyToOpen(): File? = readyToOpen.also { readyToOpen = null }

    fun openFailed(name: String, message: String) {
        result = TransferUiResult(name, success = false, message = message)
    }

    fun dismissResult() {
        result = null
    }

    fun clearError() {
        error = null
    }
}

internal fun batchDownloadSummary(downloaded: Int, failures: List<String>, skippedFolders: List<String>): String =
    listOfNotNull(
        "Downloaded $downloaded ${if (downloaded == 1) "file" else "files"}.".takeIf { downloaded > 0 },
        failures.takeIf { it.isNotEmpty() }?.let { "Couldn't download: ${it.joinToString()}" },
        skippedFolders.takeIf { it.isNotEmpty() }
            ?.let { "Folders aren't downloaded — compress them first: ${it.joinToString()}" },
    ).joinToString("\n")

internal fun mimeTypeFor(name: String): String? =
    MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())

internal fun formatByteCount(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val units = arrayOf("KB", "MB", "GB", "TB")
    var value = bytes / 1024.0
    var unitIndex = 0
    while (value >= 1024 && unitIndex < units.lastIndex) {
        value /= 1024
        unitIndex++
    }
    return "%.1f %s".format(value, units[unitIndex])
}
