package dev.otolyric

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import java.io.IOException

data class ExportRequest(val folder: Uri, val filename: String, val lyrics: String)

private fun ExportRequest.directory(context: Context) =
    DocumentFile.fromTreeUri(context, folder) ?: throw IOException("Folder unavailable")

private fun ExportRequest.localFile(): java.io.File {
    require(filename == java.io.File(filename).name && filename != "." && filename != "..") {
        "Invalid file name."
    }
    return java.io.File(requireNotNull(folder.path), filename)
}

fun ExportRequest.existing(context: Context): Uri? {
    if (folder.scheme == "file") return localFile().takeIf { it.exists() }?.let(Uri::fromFile)
    return directory(context).findFile(filename)?.uri
}

fun ExportRequest.write(context: Context, replace: Uri?) {
    if (folder.scheme == "file") {
        val target = localFile()
        if (replace == null) {
            require(target.createNewFile()) { "The destination changed. Try exporting again." }
        } else {
            require(Uri.fromFile(target) == replace && target.isFile) { "The destination changed. Try exporting again." }
        }
        try {
            target.outputStream().use { it.write(lyrics.toByteArray(Charsets.UTF_8)) }
        } catch (failure: Exception) {
            if (replace == null) target.delete()
            throw failure
        }
        return
    }
    val directory = directory(context)
    val found = directory.findFile(filename)
    require(found?.uri == replace) { "The destination changed. Select the folder again." }
    val target = found ?: directory.createFile("application/octet-stream", filename)
        ?: throw IOException("Could not create the file.")
    try {
        require(target.name == filename) { "This folder could not preserve the song filename." }
        val stream = context.contentResolver.openOutputStream(target.uri, "wt")
            ?: throw IOException("Could not open the file for writing.")
        stream.use { it.write(lyrics.toByteArray(Charsets.UTF_8)) }
    } catch (failure: Exception) {
        if (found == null) target.delete()
        throw failure
    }
}

private const val EXTERNAL_STORAGE_AUTHORITY = "com.android.externalstorage.documents"

/** Finds the exact parent folder of a document where its provider exposes document IDs or a local path. */
fun audioParentFolder(context: Context, audio: Uri): Pair<String, String>? {
    val resolver = context.contentResolver
    if (audio.authority == EXTERNAL_STORAGE_AUTHORITY && android.provider.DocumentsContract.isDocumentUri(context, audio)) {
        val id = android.provider.DocumentsContract.getDocumentId(audio)
        val parent = id.substringBeforeLast('/', id.substringBefore(':') + ":")
        if (parent.isNotEmpty()) return EXTERNAL_STORAGE_AUTHORITY to parent
    }
    val media = if (android.os.Build.VERSION.SDK_INT >= 31 && audio.scheme == "content") {
        runCatching { android.provider.MediaStore.getMediaUri(context, audio) }.getOrNull() ?: audio
    } else audio
    val path = if (audio.scheme == "file") audio.path else runCatching {
        resolver.query(media, arrayOf(android.provider.MediaStore.MediaColumns.DATA), null, null, null)
            ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
    }.getOrNull()
    path ?: return null
    val parent = java.io.File(path).canonicalFile.parentFile ?: return null
    val storage = context.getSystemService(android.os.storage.StorageManager::class.java)
    val volume = storage.getStorageVolume(parent) ?: return null
    if (android.os.Build.VERSION.SDK_INT < 30) return null
    val root = volume.directory?.canonicalFile ?: return null
    val relative = parent.relativeToOrNull(root)?.path ?: return null
    if (relative.startsWith("..")) return null
    val volumeId = if (volume.isPrimary) "primary" else volume.uuid ?: return null
    return EXTERNAL_STORAGE_AUTHORITY to "$volumeId:${if (relative == ".") "" else relative}"
}

fun isAudioParent(context: Context, folder: Uri, audio: Uri): Boolean {
    val expected = audioParentFolder(context, audio)
    if (expected != null) {
        val actual = runCatching { android.provider.DocumentsContract.getTreeDocumentId(folder) }.getOrNull()
        return folder.authority == expected.first && actual == expected.second
    }
    if (folder.authority != audio.authority || !android.provider.DocumentsContract.isDocumentUri(context, audio)) return false
    val audioId = runCatching { android.provider.DocumentsContract.getDocumentId(audio) }.getOrNull() ?: return false
    val treeId = runCatching { android.provider.DocumentsContract.getTreeDocumentId(folder) }.getOrNull() ?: return false
    val children = android.provider.DocumentsContract.buildChildDocumentsUriUsingTree(folder, treeId)
    return context.contentResolver.query(children, arrayOf(android.provider.DocumentsContract.Document.COLUMN_DOCUMENT_ID), null, null, null)
        ?.use { cursor ->
            var found = false
            while (cursor.moveToNext()) {
                if (cursor.getString(0) == audioId) { found = true; break }
            }
            found
        } ?: false
}

fun grantedAudioFolder(context: Context, audio: Uri): Uri? =
    context.contentResolver.persistedUriPermissions.asSequence()
        .filter { it.isReadPermission && it.isWritePermission }
        .map { it.uri }
        .firstOrNull { runCatching { isAudioParent(context, it, audio) }.getOrDefault(false) }

fun audioFolderHint(context: Context, audio: Uri): Uri? {
    val (authority, id) = audioParentFolder(context, audio) ?: return null
    return android.provider.DocumentsContract.buildDocumentUri(authority, id)
}

fun localAudioFolder(context: Context, audio: Uri): Uri? {
    if (android.os.Build.VERSION.SDK_INT < 30) return null
    val (authority, id) = audioParentFolder(context, audio) ?: return null
    if (authority != EXTERNAL_STORAGE_AUTHORITY) return null
    val volumeId = id.substringBefore(':')
    val path = id.substringAfter(':', "")
    val storage = context.getSystemService(android.os.storage.StorageManager::class.java)
    val volume = storage.storageVolumes.firstOrNull {
        if (volumeId.equals("primary", ignoreCase = true)) it.isPrimary
        else it.uuid.equals(volumeId, ignoreCase = true)
    } ?: return null
    val root = volume.directory?.canonicalFile ?: return null
    val folder = java.io.File(root, path).canonicalFile
    if (folder != root && !folder.path.startsWith(root.path + java.io.File.separator)) return null
    return Uri.fromFile(folder)
}
