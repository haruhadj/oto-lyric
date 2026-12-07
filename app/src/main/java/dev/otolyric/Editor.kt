package dev.otolyric

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import kotlinx.coroutines.delay

private val TimingFont = FontFamily(Font(R.font.roboto_mono))

@Composable
internal fun EditorHeader(studio: Studio, preview: Boolean, onPreview: () -> Unit, onLibrary: () -> Unit,
                         onSettings: () -> Unit, onImport: () -> Unit, onNewSong: () -> Unit, onHome: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    var offset by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(if (preview) "Preview lyrics" else "Sync lyrics", fontWeight = FontWeight.Bold, fontSize = 20.sp)
            Text(if (preview) "Live playback" else "Manual synchronization", style = MaterialTheme.typography.bodySmall)
        }
        TextButton(onClick = onPreview) { Text(if (preview) "Edit" else "✓ Done") }
        Box {
            TextButton(onClick = { menu = true }, modifier = Modifier.semantics { contentDescription = "Editor actions" }) { Text("•••") }
            DropdownMenu(menu, { menu = false }) {
                for ((label, action) in listOf("Redo" to studio::redo, "Global offset" to { offset = true },
                    "Replay selected line" to studio::replay, "Loop selected line" to studio::toggleLoop,
                    "Set A" to studio::setLoopStart, "Set B" to studio::setLoopEnd, "Clear loop" to studio::stopLoop,
                    "Home" to onHome, "Your drafts" to onLibrary, "Settings" to onSettings, "Import LRC" to onImport, "New song" to onNewSong)) {
                    DropdownMenuItem(text = { Text(label) }, enabled = when (label) {
                        "Redo" -> studio.canRedo
                        "Set B" -> studio.pointA != null
                        else -> true
                    }, onClick = { menu = false; action() })
                }
            }
        }
    }
    if (offset) OffsetDialog("Global timestamp offset", "0", false,
        onApply = { studio.shiftTimes(it.toLong()); offset = false }, onDismiss = { offset = false })
}

@Composable
internal fun OffsetDialog(title: String, initial: String, reaction: Boolean, onApply: (Int) -> Unit, onDismiss: () -> Unit) {
    var value by remember { mutableStateOf(initial) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text(title) }, text = {
        Column {
            OutlinedTextField(value, { value = it }, label = { Text("Signed milliseconds") }, singleLine = true)
            if (reaction) Row {
                TextButton(onClick = { value = "-150" }) { Text("−150 ms") }
                TextButton(onClick = { value = "0" }) { Text("Off") }
            }
        }
    }, confirmButton = { TextButton(enabled = value.toIntOrNull() != null,
        onClick = { value.toIntOrNull()?.let(onApply) }) { Text("Apply") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}

@Composable
internal fun SyncStudio(studio: Studio, preview: Boolean) {
    var position by remember { mutableLongStateOf(studio.player.currentPosition) }
    LaunchedEffect(studio) { while (true) { position = studio.player.currentPosition; delay(50) } }
    val playingLine = studio.cues.indexOfLast { (it.time ?: Long.MAX_VALUE) <= position }
    val active = if (preview) playingLine else studio.selected
    val list = rememberLazyListState()
    LaunchedEffect(active, preview) {
        if (active >= 0) list.animateScrollToItem((active - 2).coerceAtLeast(0))
    }
    var edit by remember { mutableStateOf("") }
    var text by remember { mutableStateOf("") }
    val cues = studio.cues
    val conflicts = remember(cues) {
        var last = -1L
        cues.map { cue -> cue.time?.let { val cs = it / 10; val invalid = cs <= last; last = cs; invalid } ?: false }
    }
    val synced = remember(cues) { cues.count { it.time != null } }
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(lyricFilename(studio.name).removeSuffix(".lrc"), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    fontWeight = FontWeight.Bold)
                Text("Local audio · ${studio.name.substringAfterLast('.', "Audio").uppercase()}", style = MaterialTheme.typography.bodySmall)
            }
            Text(timestamp(studio.duration).substringBefore('.'), style = MaterialTheme.typography.labelMedium)
        }
        HorizontalDivider()
        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("LYRICS · $synced/${cues.size} SYNCED", style = MaterialTheme.typography.labelSmall)
            Text(if (preview) "Live lyrics" else "Line sync", style = MaterialTheme.typography.labelSmall)
        }
        LinearProgressIndicator(progress = { synced.toFloat() / cues.size }, modifier = Modifier.fillMaxWidth())
        LazyColumn(Modifier.weight(1f), state = list) {
            itemsIndexed(cues) { index, cue ->
                val select = { studio.select(index) }
                val seek = { cue.time?.let { studio.seek(it) }; Unit }
                val selectAndSeek = { select(); seek() }
                CueRow(cue, active == index, playingLine == index, conflicts[index], preview, selectAndSeek, seek,
                    onTime = { select(); edit = "time" },
                    onAction = { select(); text = if (it == "edit") cue.text else ""; edit = it })
            }
        }
        Transport(studio, position)
    }
    when (edit) {
        "time" -> TimestampSheet(studio, studio.selected) { edit = "" }
        "edit", "insert" -> CueTextDialog(if (edit == "edit") "Edit lyric" else "Insert lyric line", text, { text = it },
            "Save", { if (edit == "edit") studio.editCueText(studio.selected, text) else studio.insertCueAfter(studio.selected, text)
                edit = "" }, { edit = "" })
        "delete" -> Confirm("Delete this lyric line?", "You can undo this edit.", "Delete",
            { edit = ""; studio.deleteSelectedCue() }, { edit = "" })
    }
}

@Composable
private fun CueRow(cue: Cue, selected: Boolean, playing: Boolean, conflict: Boolean, preview: Boolean, onSelect: () -> Unit,
                   onSeek: () -> Unit, onTime: () -> Unit, onAction: (String) -> Unit) {
    var menu by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().background(if (selected) colors.primaryContainer else Color.Transparent, RoundedCornerShape(12.dp))
        .then(if (playing) Modifier.border(1.dp, colors.secondary, RoundedCornerShape(12.dp)) else Modifier)
        .combinedClickable(onClick = if (preview) onSeek else onSelect, onDoubleClick = onSeek,
            onLongClick = if (preview) null else ({ onSelect(); menu = true }))
        .semantics { stateDescription = when {
                selected && playing -> "Selected, current playback line"
                selected -> "Selected"
                playing -> "Current playback line"
                cue.time == null -> "Unsynced"
                else -> "Synced"
            }
            if (cue.time != null) customActions = listOf(CustomAccessibilityAction("Seek to timestamp") { onSeek(); true }) }
        .heightIn(min = 52.dp).padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.widthIn(min = 78.dp).heightIn(min = 48.dp)
            .then(if (preview) Modifier else Modifier.clickable(onClickLabel = "Adjust timestamp", onClick = onTime)),
            contentAlignment = Alignment.CenterStart) {
            Text(cue.time?.let(::timestamp) ?: "--:--.--", color = if (conflict) colors.error else colors.primary,
                fontFamily = TimingFont, fontSize = 13.sp)
        }
        Text(cue.text, Modifier.weight(1f).padding(vertical = 8.dp), fontSize = 16.sp,
            color = if (selected || cue.time != null) colors.onSurface else colors.onSurfaceVariant)
        Text(if (conflict) "!" else if (cue.time != null) "✓" else "○",
            color = if (conflict) colors.error else colors.secondary)
        DropdownMenu(menu, { menu = false }) {
            for ((action, label) in listOf("time" to "Adjust timestamp", "edit" to "Edit lyric",
                "insert" to "Insert after", "delete" to "Delete line")) {
                DropdownMenuItem(text = { Text(label) }, onClick = { menu = false; onAction(action) })
            }
        }
    }
}

@Composable
private fun Transport(studio: Studio, position: Long) {
    var scrub by remember { mutableStateOf<Float?>(null) }
    val duration = studio.duration.coerceAtLeast(1)
    Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(timestamp(scrub?.toLong() ?: position), Modifier.weight(1f), fontFamily = TimingFont,
                    fontSize = 22.sp, fontWeight = FontWeight.Bold)
                TextButton(onClick = { studio.changeSpeed(when (studio.speed) { 1f -> .75f; .75f -> .5f; else -> 1f }) }) {
                    Text("${studio.speed}×")
                }
            }
            Waveform(studio, scrub?.toLong() ?: position)
            Slider(value = (scrub ?: position.toFloat()).coerceIn(0f, duration.toFloat()), onValueChange = { scrub = it },
                modifier = Modifier.semantics { contentDescription = "Song position" }, valueRange = 0f..duration.toFloat(),
                onValueChangeFinished = { scrub?.let { studio.seek(it.toLong()) }; scrub = null })
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("00:00", style = MaterialTheme.typography.labelSmall)
                Text(timestamp(studio.duration).substringBefore('.'), style = MaterialTheme.typography.labelSmall)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                for ((label, delta) in listOf("−5s" to -5000L, "−0.1s" to -100L,
                    (if (studio.playing) "Pause" else "Play") to 0L, "+0.1s" to 100L, "+5s" to 5000L)) {
                    Box(Modifier.weight(1f).heightIn(min = 48.dp).clickable(enabled = studio.ready) {
                        if (delta != 0L) studio.seek((studio.player.currentPosition + delta).coerceIn(0, duration))
                        else if (studio.playing) studio.player.pause() else {
                            if (studio.player.currentPosition >= duration) studio.player.seekTo(0)
                            studio.player.play()
                        }
                    }, contentAlignment = Alignment.Center) { Text(label, color = MaterialTheme.colorScheme.primary) }
                }
            }
        }
    }
}

@Composable
internal fun SyncDock(studio: Studio, preview: Boolean, busy: Boolean, onExport: () -> Unit) {
    val feedback = LocalHapticFeedback.current
    Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        if (preview) Button(onClick = onExport, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("Export .lrc") }
        else {
            TextButton(onClick = studio::undo, enabled = studio.canUndo) { Text("Undo") }
            Button(onClick = { if (studio.mark() && studio.hapticsEnabled) feedback.performHapticFeedback(HapticFeedbackType.TextHandleMove) },
                enabled = studio.playing, modifier = Modifier.weight(1f).heightIn(min = 68.dp), shape = RoundedCornerShape(16.dp)) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("Sync line", fontWeight = FontWeight.Bold)
                    Text("Set timestamp & advance", style = MaterialTheme.typography.labelSmall)
                }
            }
            TextButton(onClick = { studio.select(studio.selected + 1) }, enabled = studio.selected < studio.cues.lastIndex) { Text("Skip") }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TimestampSheet(studio: Studio, index: Int, close: () -> Unit) {
    val cue = studio.cues[index]
    val initial = remember { timestamp(cue.time ?: studio.player.currentPosition) }
    var minutes by remember { mutableStateOf(initial.substringBefore(':')) }
    var seconds by remember { mutableStateOf(initial.substringAfter(':').substringBefore('.')) }
    var fraction by remember { mutableStateOf(initial.substringAfter('.')) }
    val proposed = minutes.toIntOrNull()?.takeIf { it >= 0 }?.let { m ->
        seconds.toIntOrNull()?.takeIf { it in 0..59 }?.let { s ->
            fraction.toIntOrNull()?.takeIf { it in 0..99 }?.let { cs -> m * 60000L + s * 1000L + cs * 10L }
        }
    }?.takeIf { it in 0..studio.duration }
    val originalPosition = remember { studio.player.currentPosition }
    val wasPlaying = remember { studio.player.playWhenReady }
    fun dismiss() {
        studio.player.seekTo(originalPosition)
        studio.player.playWhenReady = wasPlaying
        close()
    }
    LaunchedEffect(Unit) { studio.stopLoop(); studio.player.pause() }
    ModalBottomSheet(onDismissRequest = ::dismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).imePadding().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Adjust timestamp", style = MaterialTheme.typography.titleLarge)
            Text(cue.text)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for ((label, field) in listOf("Minutes" to minutes, "Seconds" to seconds, "Centiseconds" to fraction)) {
                    OutlinedTextField(field, { if (it.all(Char::isDigit)) when (label) {
                        "Minutes" -> minutes = it
                        "Seconds" -> seconds = it
                        else -> fraction = it
                    } }, modifier = Modifier.weight(1f), label = { Text(label) }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                }
            }
            Row {
                for (delta in listOf(-500L, -100L, 100L, 500L)) {
                    TextButton(modifier = Modifier.weight(1f), enabled = proposed != null, onClick = {
                        val next = timestamp((requireNotNull(proposed) + delta).coerceIn(0, studio.duration))
                        minutes = next.substringBefore(':')
                        seconds = next.substringAfter(':').substringBefore('.')
                        fraction = next.substringAfter('.')
                    }) { Text(if (delta > 0) "+${delta / 1000f}s" else "${delta / 1000f}s") }
                }
            }
            OutlinedButton(onClick = { studio.player.seekTo(requireNotNull(proposed)); studio.player.play() },
                enabled = proposed != null, modifier = Modifier.fillMaxWidth()) { Text("Preview from timestamp") }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = ::dismiss) { Text("Cancel") }
                Button(onClick = { studio.setTime(index, requireNotNull(proposed)); dismiss() }, enabled = proposed != null) { Text("Apply") }
            }
        }
    }
}
