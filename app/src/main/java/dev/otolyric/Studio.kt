package dev.otolyric

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.*
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.delay
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

data class DraftSummary(
    val source: String,
    val name: String,
    val completed: Int,
    val total: Int,
    val editedAt: Long
)

class Studio(app: Application) : AndroidViewModel(app) {
    private val resolver = app.contentResolver
    private val preferences = app.getSharedPreferences("draft", 0)
    private val draftStore = DraftStore(app)
    private val records = linkedMapOf<String, SavedDraft>()
    val player = ExoPlayer.Builder(app).build().apply {
        setAudioAttributes(AudioAttributes.DEFAULT, true)
        setHandleAudioBecomingNoisy(true)
    }

    var error by mutableStateOf<String?>(null)
    var name by mutableStateOf("")
        private set
    var source by mutableStateOf("")
        private set
    var lyrics by mutableStateOf("")
        private set
    var cues by mutableStateOf(emptyList<Cue>())
        private set
    var selected by mutableIntStateOf(0)
        private set
    var ready by mutableStateOf(false)
        private set
    var playing by mutableStateOf(false)
        private set
    var duration by mutableLongStateOf(0)
        private set
    var audioUnavailable by mutableStateOf(false)
        private set
    var defaultSpeed by mutableFloatStateOf(preferences.getFloat("default_speed", preferences.getFloat("speed", 1f)))
        private set
    var speed by mutableFloatStateOf(defaultSpeed)
        private set
    var hapticsEnabled by mutableStateOf(preferences.getBoolean("haptics", true))
        private set
    var drafts by mutableStateOf(emptyList<DraftSummary>())
        private set
    var loopEnabled by mutableStateOf(false)
        private set
    private var loopStart = 0L
    private var loopEnd = 0L
    private var loopSeekPending = false
    private var delayedTextSave: Job? = null
    private val undoStack = mutableStateListOf<Pair<List<Cue>, Int>>()
    private val redoStack = mutableStateListOf<Pair<List<Cue>, Int>>()
    val canUndo get() = undoStack.isNotEmpty()
    val canRedo get() = redoStack.isNotEmpty()
    var compensation by mutableIntStateOf(preferences.getInt("compensation", 0))
        private set
    var pointA by mutableStateOf<Long?>(null)
        private set

    private fun clearHistory() {
        undoStack.clear()
        redoStack.clear()
    }

    init {
        loadDrafts()
        player.setPlaybackSpeed(defaultSpeed)
        player.addListener(object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                ready = player.playbackState in listOf(Player.STATE_READY, Player.STATE_ENDED)
                duration = player.duration.coerceAtLeast(0)
                playing = player.isPlaying
                if (player.playbackState == Player.STATE_READY) audioUnavailable = false
            }

            override fun onPlayerError(e: PlaybackException) {
                audioUnavailable = true
                error = "This audio file is unavailable. Locate it again to resume this draft."
            }
        })
        viewModelScope.launch {
            while (true) {
                if (loopEnabled) {
                    updateLoop(player.currentPosition)
                    delay(50)
                } else {
                    delay(250)
                }
            }
        }
        drafts.firstOrNull()?.let { resumeDraft(it.source, persist = false) }
    }

    private fun loadDrafts() {
        runCatching { draftStore.load() }
            .onSuccess { saved -> saved.forEach { records[it.source] = it } }
            .onFailure { error = "Could not open saved drafts. Check available storage space." }
        refreshDraftList()
    }

    private fun refreshDraftList() {
        drafts = records.values.map { draft ->
            DraftSummary(
                source = draft.source,
                name = draft.name,
                completed = draft.cues.count { it.time != null },
                total = draft.cues.size,
                editedAt = draft.editedAt
            )
        }.sortedByDescending(DraftSummary::editedAt)
    }

    fun open(uri: Uri) {
        runCatching {
            if (!persistCurrent()) return
            val display = displayName(uri)
            resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            val existing = records[uri.toString()]
            if (existing != null) {
                restore(existing)
            } else {
                source = uri.toString()
                name = display
                lyrics = ""
                cues = emptyList()
                selected = 0
                clearHistory()
                stopLoop()
                prepare(0)
                save()
            }
        }.onFailure { error = "Could not open this song. Select a local audio file." }
    }

    fun resumeDraft(source: String, persist: Boolean = true) {
        runCatching {
            if (persist && !persistCurrent()) return
            val record = records[source] ?: return
            restore(record)
        }.onFailure { error = "Could not resume this draft. Locate its audio file to continue." }
    }

    private fun restore(record: SavedDraft) {
        source = record.source
        name = record.name
        lyrics = record.lyrics
        cues = record.cues
        selected = record.selected.coerceIn(0, cues.lastIndex.coerceAtLeast(0))
        clearHistory()
        stopLoop()
        prepare(record.position)
    }

    private fun prepare(position: Long) {
        player.pause()
        ready = false
        audioUnavailable = false
        player.setMediaItem(MediaItem.fromUri(Uri.parse(source)), position)
        player.prepare()
        speed = defaultSpeed
        player.setPlaybackSpeed(defaultSpeed)
    }

    private fun displayName(uri: Uri): String = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
        ?.use { if (it.moveToFirst()) it.getString(0) else null }
        ?.takeIf(String::isNotBlank)
        ?: uri.lastPathSegment?.substringAfterLast('/')
        ?: "Untitled song"

    private fun currentRecord(
        source: String = this.source,
        name: String = this.name,
        position: Long = player.currentPosition
    ) = SavedDraft(
        source = source,
        name = name,
        lyrics = lyrics,
        cues = cues,
        selected = selected,
        position = position,
        editedAt = System.currentTimeMillis()
    )

    fun save() {
        persistCurrent()
    }

    private fun persistCurrent(): Boolean {
        delayedTextSave?.cancel()
        delayedTextSave = null
        if (source.isEmpty()) return true
        val record = currentRecord()
        val saved = runCatching { draftStore.save(record) }
            .onSuccess { records[source] = record }
            .onFailure { error = "Could not save this draft. Check available storage space." }
            .isSuccess
        refreshDraftList()
        return saved
    }

    fun clearDraft(sourceToDelete: String = source) {
        val record = records[sourceToDelete] ?: return
        runCatching { draftStore.delete(sourceToDelete) }.onFailure {
            error = "Could not delete this draft. Try again."
            return
        }
        records.remove(sourceToDelete)
        refreshDraftList()
        if (sourceToDelete == source) clearCurrentDraft()
        runCatching {
            resolver.releasePersistableUriPermission(Uri.parse(record.source), Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    private fun clearCurrentDraft() {
        delayedTextSave?.cancel()
        delayedTextSave = null
        player.pause()
        player.clearMediaItems()
        source = ""
        name = ""
        lyrics = ""
        cues = emptyList()
        selected = 0
        clearHistory()
        duration = 0
        ready = false
        audioUnavailable = false
        stopLoop()
    }

    fun relinkAudio(uri: Uri) {
        val newSource = uri.toString()
        val oldSource = source
        var permissionTaken = false
        var newFileWritten = false
        runCatching {
            if (newSource != oldSource && records.containsKey(newSource)) {
                error = "This audio already has a saved draft. Open it from Drafts instead."
                return
            }
            resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            permissionTaken = true
            val position = player.currentPosition
            val newName = displayName(uri)
            val record = currentRecord(source = newSource, name = newName, position = position)
            draftStore.save(record)
            newFileWritten = true
            records[newSource] = record
            source = newSource
            name = newName
            clearHistory()
            stopLoop()
            prepare(position)
            if (oldSource.isNotEmpty() && oldSource != newSource) {
                runCatching { draftStore.delete(oldSource) }.onSuccess {
                    records.remove(oldSource)
                    runCatching {
                        resolver.releasePersistableUriPermission(Uri.parse(oldSource), Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                }.onFailure { error = "Audio reopened. The previous draft copy remains in Drafts." }
            }
            refreshDraftList()
        }.onFailure {
            if (!records.containsKey(newSource) && newFileWritten) runCatching { draftStore.delete(newSource) }
            if (permissionTaken && newSource != oldSource && !records.containsKey(newSource)) runCatching {
                resolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            error = if (records.containsKey(newSource)) {
                "Audio was reopened, but playback could not start. The recovered draft is saved."
            } else {
                "Could not reopen that audio file. The saved draft is unchanged."
            }
        }
    }

    fun editSetupText(text: String) {
        lyrics = text
        delayedTextSave?.cancel()
        delayedTextSave = viewModelScope.launch {
            delay(350)
            delayedTextSave = null
            persistCurrent()
        }
    }

    fun start() {
        cues = parseLyrics(lyrics)
        selected = 0
        clearHistory()
        save()
    }

    fun applyImportedLrc(import: LrcImport) {
        lyrics = import.cues.joinToString("\n") { it.text }
        cues = import.cues
        selected = 0
        clearHistory()
        save()
    }

    private fun rememberUndo() {
        undoStack.add(cues to selected)
        redoStack.clear()
    }

    fun select(index: Int) {
        if (index !in cues.indices) return
        if (index != selected) stopLoop()
        selected = index
        save()
    }

    fun mark(): Boolean {
        val position = player.currentPosition
        if (!player.isPlaying || selected !in cues.indices) return false
        rememberUndo()
        replace(selected, cues[selected].copy(time = (position + compensation).coerceIn(0, duration)))
        stopLoop()
        selected = (selected + 1).coerceAtMost(cues.lastIndex)
        save()
        return true
    }

    private fun replace(index: Int, cue: Cue) {
        cues = cues.toMutableList().apply { set(index, cue) }
        lyrics = cues.joinToString("\n") { it.text }
    }

    fun editCueText(index: Int, text: String) {
        if (index !in cues.indices) return
        rememberUndo()
        replace(index, cues[index].copy(text = text))
        save()
    }

    fun insertCueAfter(index: Int, text: String) {
        if (index !in cues.indices || text.isBlank()) return
        rememberUndo()
        stopLoop()
        cues = cues.toMutableList().apply { add(index + 1, Cue(text.trim())) }
        selected = index + 1
        lyrics = cues.joinToString("\n") { it.text }
        save()
    }

    fun deleteSelectedCue() {
        if (selected !in cues.indices) return
        rememberUndo()
        cues = cues.toMutableList().apply { removeAt(selected) }
        selected = selected.coerceAtMost(cues.lastIndex.coerceAtLeast(0))
        lyrics = cues.joinToString("\n") { it.text }
        stopLoop()
        save()
    }

    fun undo() {
        val restored = undoStack.lastOrNull() ?: return
        val time = restored.first.getOrNull(restored.second)?.time
            ?: cues.getOrNull(restored.second)?.time
        restoreEdit(undoStack, redoStack)
        time?.let {
            seek(it)
            save()
        }
    }
    fun redo() = restoreEdit(redoStack, undoStack)

    private fun restoreEdit(from: MutableList<Pair<List<Cue>, Int>>, to: MutableList<Pair<List<Cue>, Int>>) {
        if (from.isEmpty()) return
        to.add(cues to selected)
        val (lines, index) = from.removeAt(from.lastIndex)
        stopLoop()
        cues = lines
        selected = index
        lyrics = cues.joinToString("\n") { it.text }
        save()
    }

    fun setTime(index: Int, time: Long) {
        if (time !in 0..duration || index !in cues.indices || cues[index].time == time) return
        rememberUndo()
        stopLoop()
        replace(index, cues[index].copy(time = time))
        save()
    }

    fun shiftTimes(delta: Long) {
        val shifted = shiftLyrics(cues, delta, duration)
        if (shifted == null) {
            error = "The offset would move a timestamp outside the song."
            return
        }
        if (shifted == cues) return
        rememberUndo()
        stopLoop()
        cues = shifted
        save()
    }

    fun setReactionOffset(value: Int) {
        compensation = value
        preferences.edit().putInt("compensation", value).apply()
    }

    fun seek(position: Long) {
        if (loopEnabled) stopLoop()
        player.seekTo(position.coerceIn(0, duration))
    }

    fun setLoopStart() {
        stopLoop()
        pointA = player.currentPosition
    }

    fun setLoopEnd() {
        val start = pointA ?: return
        val end = player.currentPosition
        if (end <= start) {
            error = "Choose an end after the loop start."
            return
        }
        loopStart = start
        loopEnd = end
        loopSeekPending = false
        loopEnabled = true
        player.seekTo(start)
        player.play()
    }

    fun changeSpeed(value: Float) {
        speed = value
        player.setPlaybackSpeed(value)
    }

    fun updateDefaultSpeed(value: Float) {
        defaultSpeed = value
        preferences.edit().putFloat("default_speed", value).remove("speed").apply()
        changeSpeed(value)
    }

    fun updateHapticsEnabled(enabled: Boolean) {
        hapticsEnabled = enabled
        preferences.edit().putBoolean("haptics", enabled).apply()
    }

    fun replay() {
        val time = cues.getOrNull(selected)?.time ?: return
        stopLoop()
        player.seekTo((time - 2000).coerceAtLeast(0))
        player.play()
    }

    fun toggleLoop() {
        if (loopEnabled) {
            stopLoop()
            return
        }
        if (!updateLoopBounds(selected)) return
        loopEnabled = true
        loopSeekPending = false
        player.seekTo(loopStart)
        player.play()
    }

    fun stopLoop() {
        pointA = null
        loopEnabled = false
        loopSeekPending = false
    }

    fun updateLoop(position: Long) {
        if (position < loopEnd) loopSeekPending = false
        val playbackEnded = player.playbackState == Player.STATE_ENDED
        if (loopEnabled && (player.isPlaying || playbackEnded) && position >= loopEnd && !loopSeekPending) {
            loopSeekPending = true
            player.seekTo(loopStart)
            player.play()
        }
    }

    private fun updateLoopBounds(index: Int): Boolean {
        val start = cues.getOrNull(index)?.time ?: return false
        val next = cues.asSequence().mapNotNull(Cue::time).filter { it > start }.minOrNull() ?: duration
        val end = next.coerceAtMost(duration)
        if (end <= start) return false
        loopStart = (start - 2000).coerceAtLeast(0)
        loopEnd = end
        loopSeekPending = false
        return true
    }

    override fun onCleared() { player.release() }
}
