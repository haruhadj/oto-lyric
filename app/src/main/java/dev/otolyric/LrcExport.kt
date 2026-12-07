package dev.otolyric

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import java.io.IOException

data class ExportRequest(val folder: Uri, val filename: String, val lyrics: String)

private fun ExportRequest.directory(context: Context) =
    DocumentFile.fromTreeUri(context, folder) ?: throw IOException("Folder unavailable")

fun ExportRequest.existing(context: Context) = directory(context).findFile(filename)?.uri

fun ExportRequest.write(context: Context, replace: Uri?) {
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
