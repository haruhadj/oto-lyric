package dev.otolyric

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest

data class SavedDraft(
    val source: String,
    val name: String,
    val lyrics: String,
    val cues: List<Cue>,
    val selected: Int,
    val position: Long,
    val editedAt: Long
)

class DraftStore(context: Context) {
    private val appContext = context.applicationContext
    private val preferences = appContext.getSharedPreferences("draft", Context.MODE_PRIVATE)
    private val directory = File(appContext.filesDir, "drafts")

    fun load(): List<SavedDraft> {
        check(directory.exists() || directory.mkdirs()) { "Could not access draft storage." }
        val loaded = directory.listFiles { file -> file.extension == "json" }
            .orEmpty()
            .mapNotNull { file -> runCatching { read(file) }.getOrNull() }
        if (loaded.isNotEmpty()) return loaded
        return migrateLegacyDraft()?.let(::listOf).orEmpty()
    }

    fun save(draft: SavedDraft) {
        check(directory.exists() || directory.mkdirs()) { "Could not create draft storage." }
        val destination = fileFor(draft.source)
        val temporary = File(directory, "${destination.name}.tmp")
        FileOutputStream(temporary).use { stream ->
            stream.write(draft.toJson().toString().toByteArray(Charsets.UTF_8))
            stream.fd.sync()
        }
        check(temporary.renameTo(destination)) { "Could not save the draft." }
        check(read(destination).source == draft.source) { "Could not verify the saved draft." }
    }

    fun delete(source: String) {
        val file = fileFor(source)
        check(!file.exists() || file.delete()) { "Could not delete the draft." }
    }

    private fun migrateLegacyDraft(): SavedDraft? {
        val legacy = preferences.getString("session", null) ?: return null
        val old = JSONObject(legacy)
        val lyrics = old.optString("lyrics")
        val times = old.optJSONArray("times") ?: JSONArray()
        val oldLines = if (times.length() > 0) parseLyrics(lyrics) else emptyList()
        val cues = oldLines.mapIndexed { index, cue ->
            cue.copy(time = times.optLong(index, -1).takeIf { it >= 0 })
        }
        val draft = SavedDraft(
            source = old.getString("source"),
            name = old.getString("name"),
            lyrics = lyrics,
            cues = cues,
            selected = old.optInt("selected"),
            position = old.optLong("position"),
            editedAt = System.currentTimeMillis()
        )
        save(draft)
        val verified = read(fileFor(draft.source))
        check(verified == draft) { "Could not verify the migrated draft." }
        preferences.edit().remove("session").commit()
        return verified
    }

    private fun fileFor(source: String): File {
        val hash = MessageDigest.getInstance("SHA-256").digest(source.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        return File(directory, "$hash.json")
    }

    private fun read(file: File): SavedDraft {
        val json = JSONObject(file.readText(Charsets.UTF_8))
        val jsonCues = json.optJSONArray("cues") ?: JSONArray()
        val cues = List(jsonCues.length()) { index ->
            val item = jsonCues.getJSONObject(index)
            Cue(item.optString("text"), item.optLong("time", -1).takeIf { it >= 0 })
        }
        return SavedDraft(
            source = json.getString("source"),
            name = json.getString("name"),
            lyrics = json.optString("lyrics"),
            cues = cues,
            selected = json.optInt("selected"),
            position = json.optLong("position"),
            editedAt = json.optLong("editedAt")
        )
    }

    private fun SavedDraft.toJson() = JSONObject()
        .put("source", source)
        .put("name", name)
        .put("lyrics", lyrics)
        .put("cues", JSONArray().also { array ->
            cues.forEach { cue -> array.put(JSONObject().put("text", cue.text).put("time", cue.time ?: -1)) }
        })
        .put("selected", selected)
        .put("position", position)
        .put("editedAt", editedAt)
}
