package io.github.lordofpolls.shellwave.feature.session

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import io.github.lordofpolls.shellwave.ssh.SshConnection
import io.github.lordofpolls.shellwave.ui.design.MachineText

/**
 * Renders whatever [controller] needs shown, and owns the SAF launchers that drive it.
 *
 * Rendered from the root of `MainActivity`'s content: a launcher's saved key depends on where it sits
 * in the composition, so one that moved with a fold or a navigation would lose the picker's result.
 */
@Composable
internal fun FileTransferDialogs(
    controller: FileTransferController,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current

    // Path unknown: prompt for it, then hand off to pendingDownload exactly like a tap would.
    controller.downloadPathPrompt?.let { connection ->
        RemotePathPromptDialog(
            title = "Download file",
            label = "Remote path",
            confirmLabel = "Next",
            connection = connection,
            pickerMode = RemotePickerMode.FILE,
            onConfirm = controller::confirmDownloadPath,
            onDismiss = controller::dismissDownloadPathPrompt,
        )
    }

    // ACTION_CREATE_DOCUMENT does not prompt "replace this file?" when an existing name is chosen;
    // it returns the existing document's Uri silently, so this checks the returned Uri for content
    // itself before the controller decides whether to write or confirm.
    val createDocument =
        rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { uri ->
            // The download outlives this Activity, so its callback must not hold it.
            val appContext = context.applicationContext
            val size = uri?.let { existingSize(context, it) }
            val requestedAt = controller.pendingDownload?.requestedAt
            controller.downloadDestinationPicked(
                uri,
                alreadyHasContent = size != null && size > 0,
                deleteUnfinished = if (
                    uri != null && requestedAt != null &&
                    isMadeByPicker(size, lastModified(context, uri), requestedAt)
                ) {
                    { deleteDocument(appContext, uri) }
                } else {
                    null
                },
            )
        }
    val openTree =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
            // The batch outlives this Activity, so its callbacks must not hold it.
            val appContext = context.applicationContext
            controller.batchDestinationPicked(
                tree,
                createTarget = { treeUri, name -> createDocumentIn(appContext, treeUri, name) },
                deleteTarget = { uri -> deleteDocument(appContext, uri) },
            )
        }

    // "Upload file" (explicit action): pick a local source first...
    val openDocument =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            controller.uploadSourcePicked(uri, uri?.let { displayNameForUpload(context, it) } ?: "")
        }

    LaunchedEffect(controller.picker.requestId) {
        if (!controller.picker.claim()) return@LaunchedEffect
        val download = controller.pendingDownload
        when {
            download != null -> createDocument.launch(download.remotePath.substringAfterLast('/').ifBlank { "download" })
            controller.pendingBatch != null -> openTree.launch(null)
            controller.uploadSourcePrompt != null -> openDocument.launch(arrayOf("*/*"))
        }
    }

    val readyToOpen = controller.readyToOpen
    LaunchedEffect(readyToOpen) {
        val file = controller.takeReadyToOpen() ?: return@LaunchedEffect
        try {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            val view = Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, mimeTypeFor(file.name) ?: "*/*")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            context.startActivity(Intent.createChooser(view, null))
        } catch (e: ActivityNotFoundException) {
            controller.openFailed(file.name, "No app on this device can open \"${file.name}\".")
        } catch (e: IllegalArgumentException) {
            controller.openFailed(file.name, "Couldn't share \"${file.name}\" with another app.")
        }
    }

    // ...then name the remote destination.
    controller.uploadDestinationPrompt?.let { pending ->
        RemotePathPromptDialog(
            title = "Upload \"${pending.sourceName}\"",
            label = "Remote destination path",
            confirmLabel = "Upload",
            initialValue = pending.initialDirectory?.let { remoteChildPath(it, pending.sourceName) }
                ?: pending.sourceName,
            connection = pending.connection,
            pickerMode = RemotePickerMode.DIRECTORY,
            onConfirm = controller::confirmUploadDestination,
            onDismiss = controller::dismissUploadDestinationPrompt,
        )
    }

    // The remote side has no prompt of its own. Declining leaves the remote file untouched: nothing
    // is written before this point.
    controller.overwriteConfirm?.let { request ->
        AlertDialog(
            onDismissRequest = controller::dismissOverwrite,
            title = { Text("Overwrite remote file?") },
            text = { Text("\"${request.remotePath}\" already exists on the server. Replace it?") },
            confirmButton = { TextButton(onClick = controller::confirmOverwrite) { Text("Overwrite") } },
            dismissButton = { TextButton(onClick = controller::dismissOverwrite) { Text("Cancel") } },
        )
    }

    // The local gate. Declining discards pendingDownload without ever opening the Uri for writing,
    // so the existing file is left exactly as it was.
    controller.localOverwriteConfirm?.let {
        AlertDialog(
            onDismissRequest = controller::dismissLocalOverwrite,
            title = { Text("Overwrite local file?") },
            text = { Text("This file already has content. Replace it?") },
            confirmButton = { TextButton(onClick = controller::confirmLocalOverwrite) { Text("Overwrite") } },
            dismissButton = { TextButton(onClick = controller::dismissLocalOverwrite) { Text("Cancel") } },
        )
    }

    val progress by controller.progress.collectAsState()
    progress?.let { p ->
        AlertDialog(
            onDismissRequest = {}, // Cancel is the only way out while a transfer is running
            title = { Text(p.label) },
            text = {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Transferring…")
                    // Without tabular figures the digits change width as the count ticks up and the
                    // line jitters.
                    MachineText(
                        if (p.totalBytes != null && p.totalBytes > 0) {
                            "${formatByteCount(p.bytesTransferred)} / ${formatByteCount(p.totalBytes)}"
                        } else {
                            formatByteCount(p.bytesTransferred)
                        },
                    )
                }
            },
            confirmButton = { TextButton(onClick = controller::cancelActiveTransfer) { Text("Cancel") } },
        )
    }

    controller.result?.let { result ->
        AlertDialog(
            onDismissRequest = controller::dismissResult,
            title = { Text(result.label) },
            text = {
                Text(
                    result.message,
                    color = if (result.success) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error,
                )
            },
            confirmButton = { TextButton(onClick = controller::dismissResult) { Text("OK") } },
        )
    }

    controller.error?.let { message ->
        AlertDialog(
            onDismissRequest = controller::clearError,
            title = { Text("Couldn't transfer file") },
            text = { Text(message) },
            confirmButton = { TextButton(onClick = controller::clearError) { Text("OK") } },
        )
    }
}

/**
 * Typing a remote path is the primary control here, no fallback. RemotePathPickerDialog opens over
 * this one and writes its answer back into this field, so the user always confirms a path they can
 * see and edit, and a server that cannot be browsed costs them nothing but a cancelled dialog.
 *
 * A picked directory is joined to whatever filename the field already holds ([remoteChildPath]),
 * which is what makes "Use this folder" work during an upload - the source filename is already
 * sitting there. A picked file replaces the field outright.
 */
@Composable
private fun RemotePathPromptDialog(
    title: String,
    label: String,
    confirmLabel: String,
    initialValue: String = "",
    connection: SshConnection,
    pickerMode: RemotePickerMode,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var path by key(initialValue) { rememberSaveable { mutableStateOf(initialValue) } }
    var browsing by remember { mutableStateOf(false) }

    if (browsing) {
        RemotePathPickerDialog(
            connection = connection,
            mode = pickerMode,
            startPath = startingDirectoryFor(path),
            onPick = { picked, isDirectory ->
                path = if (isDirectory) remoteChildPath(
                    picked,
                    path.substringAfterLast('/')
                ) else picked
                browsing = false
            },
            onDismiss = { browsing = false },
        )
        return
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                OutlinedTextField(
                    value = path,
                    onValueChange = { path = it },
                    label = { Text(label) },
                    singleLine = true,
                    modifier = Modifier.padding(top = 4.dp)
                )
                TextButton(onClick = { browsing = true }, modifier = Modifier.padding(top = 4.dp)) {
                    Icon(
                        Icons.Outlined.FolderOpen,
                        contentDescription = null,
                        modifier = Modifier.padding(end = 8.dp)
                    )
                    Text("Browse the server")
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(path) },
                enabled = path.isNotBlank()
            ) { Text(confirmLabel) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

private fun displayNameForUpload(context: Context, uri: Uri): String =
    runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
    }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/') ?: "file"

/**
 * Queried, not opened for writing: the download path only truncates on its own later
 * `getOutputStream("wt")` call, so the original content is still intact when this reads
 * [OpenableColumns.SIZE].
 *
 * Null when the provider doesn't report a size. That must not ask to overwrite, which would block
 * every new file from such a provider.
 */
private fun existingSize(context: Context, uri: Uri): Long? =
    runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0) else null
            }
    }.getOrNull()

private fun lastModified(context: Context, uri: Uri): Long? =
    runCatching {
        context.contentResolver.query(uri, arrayOf(DocumentsContract.Document.COLUMN_LAST_MODIFIED), null, null, null)
            ?.use { cursor -> if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0) else null }
    }.getOrNull()

private fun deleteDocument(context: Context, uri: Uri) {
    runCatching { DocumentsContract.deleteDocument(context.contentResolver, uri) }
}

private fun createDocumentIn(context: Context, tree: Uri, name: String): Uri? =
    runCatching {
        val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        DocumentsContract.createDocument(
            context.contentResolver,
            parent,
            mimeTypeFor(name) ?: "application/octet-stream",
            name,
        )
    }.getOrNull()
