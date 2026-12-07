package dev.otolyric

import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val Mint = Color(0xff4be2b4)
private val Ink = Color(0xff111714)
private val Panel = Color(0xff1a211e)
private val Quiet = Color(0xffaab7b1)

private enum class Destination { Studio, Library, Settings }

class MainActivity : ComponentActivity() {
    private val studio by lazy { ViewModelProvider(this)[Studio::class.java] }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = android.graphics.Color.rgb(17, 23, 20)
        window.navigationBarColor = android.graphics.Color.rgb(17, 23, 20)
        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = Mint,
                    onPrimary = Ink,
                    primaryContainer = Color(0xff244c3e),
                    onPrimaryContainer = Color(0xffb8ffe2),
                    secondary = Color(0xffc2d2c9),
                    background = Ink,
                    surface = Panel,
                    surfaceVariant = Color(0xff28312c),
                    onSurfaceVariant = Quiet,
                    outline = Color(0xff3a4740)
                ),
                typography = Typography()
            ) { OtoLyric(studio) }
        }
    }

    override fun onStop() {
        studio.player.pause()
        studio.save()
        super.onStop()
    }
}

@Composable
private fun OtoLyric(studio: Studio) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var preview by rememberSaveable { mutableStateOf(false) }
    var destination by rememberSaveable { mutableStateOf(Destination.Studio) }
    var confirmNew by rememberSaveable { mutableStateOf(false) }
    var pendingImport by remember { mutableStateOf<LrcImport?>(null) }
    var importing by remember { mutableStateOf(false) }
    var relinking by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var replacement by remember { mutableStateOf<Pair<ExportRequest, Uri>?>(null) }

    fun saveFile(request: ExportRequest, target: Uri?) {
        busy = true
        scope.launch {
            runCatching { withContext(Dispatchers.IO) { request.write(context, target) } }
                .onSuccess { snackbar.showSnackbar("Saved as ${request.filename}") }
                .onFailure { studio.error = it.localizedMessage ?: "Could not save the lyrics." }
            busy = false
        }
    }

    val pickSong = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            if (relinking) studio.relinkAudio(uri) else studio.open(uri)
            relinking = false
            preview = false
            destination = Destination.Studio
        } else {
            relinking = false
        }
    }
    val pickLrc = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            importing = true
            runCatching {
                withContext(Dispatchers.IO) {
                    val filename = context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
                        ?.use { if (it.moveToFirst()) it.getString(0) else null } ?: "Imported lyrics.lrc"
                    val content = context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                        ?: error("Could not read this LRC file.")
                    parseLrc(content, filename)
                }
            }.onSuccess { pendingImport = it }
                .onFailure { studio.error = it.message ?: "Could not read this LRC file." }
            importing = false
        }
    }
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null && studio.cues.isNotEmpty() && firstInvalid(studio.cues) == -1) {
            val request = ExportRequest(uri, lyricFilename(studio.name), renderLyrics(studio.cues))
            busy = true
            scope.launch {
                runCatching { withContext(Dispatchers.IO) { request.existing(context) } }
                    .onSuccess { existing ->
                        busy = false
                        if (existing == null) saveFile(request, null) else replacement = request to existing
                    }
                    .onFailure { busy = false; studio.error = "Could not access that folder." }
            }
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            if (destination == Destination.Studio && studio.cues.isNotEmpty()) {
                SyncDock(studio, preview, busy, onExport = {
                    val invalid = firstInvalid(studio.cues)
                    if (invalid >= 0) {
                        studio.player.pause()
                        preview = false
                        studio.select(invalid)
                        studio.error = "Line ${invalid + 1} still needs a timestamp."
                    } else if (!busy) pickFolder.launch(null)
                })
            } else AppNavigation(destination) { destination = it }
        }
    ) { insets ->
        Column(Modifier.fillMaxSize().padding(insets).imePadding()) {
            Header(studio.name, destination,
                onNewSong = { confirmNew = true },
                onImportLrc = {
                    studio.player.pause()
                    studio.stopLoop()
                    preview = false
                    pickLrc.launch(arrayOf("text/*", "application/octet-stream"))
                },
                onLibrary = { destination = Destination.Library },
                onSettings = { destination = Destination.Settings })
            when (destination) {
                Destination.Studio -> when {
                    studio.name.isEmpty() -> Welcome { pickSong.launch(arrayOf("audio/*")) }
                    studio.audioUnavailable -> MissingAudio { relinking = true; pickSong.launch(arrayOf("audio/*")) }
                    studio.cues.isEmpty() -> LyricsSetup(studio, onImportLrc = {
                        studio.player.pause()
                        studio.stopLoop()
                        pickLrc.launch(arrayOf("text/*", "application/octet-stream"))
                    }, importing = importing)
                    else -> SyncStudio(studio, preview, onPreview = { preview = it })
                }
                Destination.Library -> Library(studio,
                    onResume = { source -> studio.resumeDraft(source); destination = Destination.Studio },
                    onChooseSong = { pickSong.launch(arrayOf("audio/*")) },
                    onDelete = studio::clearDraft)
                Destination.Settings -> Settings(studio)
            }
        }
    }

    BackHandler(enabled = destination != Destination.Studio) { destination = Destination.Studio }

    if (confirmNew) Confirm(
        title = "Start a new song?",
        message = "Your current draft will be saved so you can return to it later.",
        action = "Choose song",
        confirm = { confirmNew = false; pickSong.launch(arrayOf("audio/*")) },
        cancel = { confirmNew = false }
    )
    pendingImport?.let { imported ->
        Confirm(
            title = "Import ${imported.filename}?",
            message = buildString {
                append("${imported.cues.size} timed lyric lines will be added.")
                if (imported.offsetMs != 0L) append(" LRC offset: ${imported.offsetMs} ms.")
                if (imported.ignoredMetadata > 0) append(" ${imported.ignoredMetadata} metadata lines will be skipped.")
                if (studio.lyrics.isNotBlank()) append(" This replaces the lyrics and timing in the current draft.")
            },
            action = if (studio.lyrics.isNotBlank()) "Replace lyrics" else "Import lyrics",
            confirm = { studio.applyImportedLrc(imported); pendingImport = null },
            cancel = { pendingImport = null }
        )
    }
    replacement?.let { (request, target) -> Confirm(
        title = "Replace ${request.filename}?",
        message = "A file with this name is already in that folder.",
        action = "Replace",
        confirm = { replacement = null; saveFile(request, target) },
        cancel = { replacement = null }
    ) }
    studio.error?.let { message -> AlertDialog(
        onDismissRequest = { studio.error = null },
        title = { Text("Couldn't finish that") },
        text = { Text(message) },
        confirmButton = { TextButton(onClick = { studio.error = null }) { Text("OK") } }
    ) }
}

@Composable
private fun Header(
    song: String,
    destination: Destination,
    onNewSong: () -> Unit,
    onImportLrc: () -> Unit,
    onLibrary: () -> Unit,
    onSettings: () -> Unit
) {
    var menuOpen by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(Modifier.size(34.dp).clip(RoundedCornerShape(11.dp)).background(Mint), contentAlignment = Alignment.Center) {
                Text("o", color = Ink, fontWeight = FontWeight.Black, style = MaterialTheme.typography.titleLarge)
            }
            Column {
                Text("oto lyric", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Text(when (destination) {
                    Destination.Studio -> if (song.isNotEmpty()) "SYNC STUDIO" else "LYRIC TIMING STUDIO"
                    Destination.Library -> "YOUR DRAFT"
                    Destination.Settings -> "PREFERENCES"
                }, style = MaterialTheme.typography.labelSmall, color = Quiet)
            }
        }
        if (destination == Destination.Studio && song.isNotEmpty()) {
            Box {
                TextButton(onClick = { menuOpen = true }) { Text("More") }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    DropdownMenuItem(text = { Text("Your drafts") }, onClick = { menuOpen = false; onLibrary() })
                    DropdownMenuItem(text = { Text("Settings") }, onClick = { menuOpen = false; onSettings() })
                    DropdownMenuItem(text = { Text("Import LRC") }, onClick = { menuOpen = false; onImportLrc() })
                    DropdownMenuItem(text = { Text("New song") }, onClick = { menuOpen = false; onNewSong() })
                }
            }
        }
    }
}

@Composable
private fun AppNavigation(selected: Destination, onSelect: (Destination) -> Unit) {
    NavigationBar(containerColor = Panel) {
        Destination.entries.forEach { destination ->
            NavigationBarItem(
                selected = selected == destination,
                onClick = { onSelect(destination) },
                icon = { NavigationMark(destination, selected == destination) },
                label = {
                    Text(when (destination) {
                        Destination.Studio -> "Studio"
                        Destination.Library -> "Drafts"
                        Destination.Settings -> "Settings"
                    })
                },
                alwaysShowLabel = true
            )
        }
    }
}

@Composable
private fun NavigationMark(destination: Destination, selected: Boolean) {
    val tint = if (selected) Mint else Quiet
    Canvas(Modifier.size(22.dp)) {
        val stroke = 1.8.dp.toPx()
        when (destination) {
            Destination.Studio -> {
                val heights = listOf(.35f, .68f, .45f, .9f, .55f, .3f, .7f)
                heights.forEachIndexed { index, height ->
                    val x = size.width * (index + 1) / 8f
                    drawLine(tint, androidx.compose.ui.geometry.Offset(x, size.height * (1 - height) / 2),
                        androidx.compose.ui.geometry.Offset(x, size.height * (1 + height) / 2), stroke, cap = androidx.compose.ui.graphics.StrokeCap.Round)
                }
            }
            Destination.Library -> {
                repeat(3) { row ->
                    val y = size.height * (row + 1) / 4f
                    drawLine(tint, androidx.compose.ui.geometry.Offset(size.width * .12f, y),
                        androidx.compose.ui.geometry.Offset(size.width * .88f, y), stroke, cap = androidx.compose.ui.graphics.StrokeCap.Round)
                }
            }
            Destination.Settings -> {
                drawCircle(tint, radius = size.minDimension * .25f, style = androidx.compose.ui.graphics.drawscope.Stroke(stroke))
                repeat(4) { ray ->
                    val angle = ray * Math.PI / 2
                    val center = androidx.compose.ui.geometry.Offset(size.width / 2, size.height / 2)
                    val inner = size.minDimension * .34f
                    val outer = size.minDimension * .47f
                    drawLine(tint,
                        androidx.compose.ui.geometry.Offset(center.x + kotlin.math.cos(angle).toFloat() * inner, center.y + kotlin.math.sin(angle).toFloat() * inner),
                        androidx.compose.ui.geometry.Offset(center.x + kotlin.math.cos(angle).toFloat() * outer, center.y + kotlin.math.sin(angle).toFloat() * outer), stroke, cap = androidx.compose.ui.graphics.StrokeCap.Round)
                }
            }
        }
    }
}

@Composable
private fun Library(studio: Studio, onResume: (String) -> Unit, onChooseSong: () -> Unit, onDelete: (String) -> Unit) {
    var deleting by remember { mutableStateOf<String?>(null) }
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text("Your drafts", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
                Text("Your sync progress is saved on this device.", color = Quiet)
            }
        }
        if (studio.drafts.isEmpty()) {
            item {
                Surface(color = Panel, shape = RoundedCornerShape(20.dp)) {
                    Column(Modifier.fillMaxWidth().padding(22.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("Nothing here yet", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                        Text("Choose a song to start a draft. Your timing progress will appear here.", color = Quiet)
                        Button(onClick = onChooseSong, modifier = Modifier.fillMaxWidth().height(52.dp),
                            shape = RoundedCornerShape(16.dp)) { Text("Choose a song") }
                    }
                }
            }
        } else {
            items(studio.drafts, key = DraftSummary::source) { draft ->
                Surface(color = Panel, shape = RoundedCornerShape(20.dp)) {
                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        SongPanel(draft.name, if (draft.total == 0) "Lyrics not synced yet" else "${draft.completed} of ${draft.total} lines timed")
                        if (draft.total > 0) {
                            LinearProgressIndicator(progress = { draft.completed.toFloat() / draft.total }, modifier = Modifier.fillMaxWidth())
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Button(onClick = { onResume(draft.source) }, modifier = Modifier.weight(1f).height(50.dp),
                                shape = RoundedCornerShape(16.dp)) { Text("Resume") }
                            TextButton(onClick = { deleting = draft.source }) {
                                Text("Delete", color = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                }
            }
        }
    }
    deleting?.let { source -> Confirm("Delete this draft?", "Its saved lyric timing will be removed. The audio and exported files will remain.",
        "Delete", { deleting = null; onDelete(source) }, { deleting = null }) }
}

@Composable
private fun Settings(studio: Studio) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp)
    ) {
        Text("Settings", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
        Text("Make the sync controls work the way you like.", color = Quiet)
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Default playback speed", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Medium)
            Text("Useful for timing fast vocals. You can still change speed while syncing.", color = Quiet)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(.5f, .75f, 1f).forEach { speed ->
                FilterChip(selected = studio.defaultSpeed == speed, onClick = { studio.updateDefaultSpeed(speed) },
                        label = { Text(if (speed == 1f) "1×" else "${speed}×") })
                }
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outline)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(end = 16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Tap feedback", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Medium)
                Text("Vibrate lightly when marking a lyric line.", color = Quiet)
            }
            Switch(checked = studio.hapticsEnabled, onCheckedChange = studio::updateHapticsEnabled)
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outline)
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("About Oto-Lyric", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Medium)
            Text("Offline lyric timing · LRC export", color = Quiet)
            Text("Version 1.0", color = Quiet, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun Welcome(onPick: () -> Unit) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp),
        verticalArrangement = Arrangement.Center
    ) {
        Box(Modifier.size(64.dp).clip(RoundedCornerShape(22.dp)).background(Panel), Alignment.Center) {
            Text("♫", color = Mint, style = MaterialTheme.typography.headlineLarge)
        }
        Spacer(Modifier.height(28.dp))
        Text("Lyrics that land\non the beat.", style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(12.dp))
        Text("Tap along to your song and make a perfectly timed LRC file.", color = Quiet, style = MaterialTheme.typography.bodyLarge)
        Spacer(Modifier.height(28.dp))
        Button(onClick = onPick, modifier = Modifier.fillMaxWidth().height(56.dp), shape = RoundedCornerShape(18.dp)) {
            Text("Choose a song", fontWeight = FontWeight.SemiBold)
        }
        Spacer(Modifier.height(12.dp))
        Text("Works offline with audio on your device", color = Quiet, style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
private fun LyricsSetup(studio: Studio, onImportLrc: () -> Unit, importing: Boolean) {
    val clipboard = LocalClipboardManager.current
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text("Prepare your lyrics", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
        SongPanel(studio.name, timestamp(studio.duration))
        OutlinedTextField(
            value = studio.lyrics,
            onValueChange = studio::editSetupText,
            modifier = Modifier.fillMaxWidth().heightIn(min = 200.dp),
            shape = RoundedCornerShape(18.dp),
            minLines = 7,
            label = { Text("Lyrics") },
            placeholder = { Text("Paste your lyrics here, one line at a time") },
            supportingText = { Text("Each line becomes a separate sync point.") }
        )
        OutlinedButton(
            onClick = { clipboard.getText()?.text?.let {
                studio.editSetupText(if (studio.lyrics.isBlank()) it else studio.lyrics + "\n" + it)
            } },
            modifier = Modifier.fillMaxWidth().height(50.dp), shape = RoundedCornerShape(16.dp)
        ) { Text("Paste from clipboard") }
        OutlinedButton(
            onClick = onImportLrc,
            enabled = !importing,
            modifier = Modifier.fillMaxWidth().height(50.dp), shape = RoundedCornerShape(16.dp)
        ) { Text(if (importing) "Reading LRC…" else "Import existing LRC") }
        if (studio.canUndo) TextButton(onClick = studio::undo, modifier = Modifier.fillMaxWidth()) {
            Text("Undo delete")
        }
        Button(
            onClick = studio::start,
            enabled = studio.ready && studio.lyrics.isNotBlank(),
            modifier = Modifier.fillMaxWidth().height(54.dp), shape = RoundedCornerShape(18.dp)
        ) { Text("Continue to sync") }
    }
}

@Composable
private fun MissingAudio(onLocate: () -> Unit) {
    Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally) {
        Text("Audio file unavailable", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(8.dp))
        Text("Your lyrics and timing are safe. Locate the audio file to keep syncing and previewing.", color = Quiet)
        Spacer(Modifier.height(20.dp))
        Button(onClick = onLocate, modifier = Modifier.fillMaxWidth().height(52.dp), shape = RoundedCornerShape(16.dp)) {
            Text("Locate audio")
        }
    }
}

@Composable
private fun SongPanel(name: String, length: String) {
    Surface(shape = RoundedCornerShape(18.dp), color = Panel) {
        Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(46.dp).clip(RoundedCornerShape(14.dp)).background(Color(0xff25392f)), Alignment.Center) {
                Text("♫", color = Mint, style = MaterialTheme.typography.titleLarge)
            }
            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium)
                Text("Ready to sync · $length", color = Quiet, style = MaterialTheme.typography.bodySmall)
            }
            Box(Modifier.size(9.dp).clip(CircleShape).background(Mint))
        }
    }
}

@Composable
private fun SyncStudio(studio: Studio, preview: Boolean, onPreview: (Boolean) -> Unit) {
    var position by remember { mutableLongStateOf(studio.player.currentPosition) }
    var scrub by remember { mutableStateOf<Float?>(null) }
    var editingText by remember { mutableStateOf(false) }
    var insertingText by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var lyricText by remember { mutableStateOf("") }
    val list = rememberLazyListState()
    val active = studio.cues.indexOfLast { it.time?.let { time -> time <= position } == true }

    LaunchedEffect(studio.player) {
        while (true) {
            position = studio.player.currentPosition
            delay(60)
        }
    }
    LaunchedEffect(preview, active) { if (preview && active >= 0) list.animateScrollToItem(active) }
    LaunchedEffect(preview, studio.selected) { if (!preview) list.animateScrollToItem(studio.selected.coerceIn(0, studio.cues.lastIndex)) }

    Column(Modifier.fillMaxSize()) {
        Column(Modifier.weight(1f)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Text(studio.name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Medium)
                Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = CircleShape) {
                    Text("${studio.cues.count { it.time != null }} / ${studio.cues.size} synced",
                        Modifier.padding(horizontal = 12.dp, vertical = 7.dp), style = MaterialTheme.typography.labelMedium)
                }
            }
            if (!preview) {
                val cue = studio.cues[studio.selected]
                val next = studio.cues.getOrNull(studio.selected + 1)
                Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp)) {
                    Text(if (cue.time == null) "UP NEXT" else "ADJUST TIMING",
                        style = MaterialTheme.typography.labelSmall, color = Mint, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(6.dp))
                    Text(cue.text, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
                    if (next != null) {
                        Spacer(Modifier.height(6.dp))
                        Text("Next · ${next.text}", color = Quiet, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AssistChip(onClick = studio::replay, enabled = cue.time != null,
                        label = { Text("Replay lead-in") })
                    AssistChip(onClick = studio::toggleLoop, enabled = cue.time != null && studio.ready,
                        label = { Text(if (studio.loopEnabled) "Stop loop" else "Loop line") })
                    AssistChip(onClick = { studio.nudge(-50) }, enabled = cue.time != null,
                        label = { Text("−0.05s") })
                    AssistChip(onClick = { studio.nudge(50) }, enabled = cue.time != null,
                        label = { Text("+0.05s") })
                }
                FlowRow(Modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    TextButton(onClick = { studio.player.pause(); lyricText = cue.text; editingText = true }) { Text("Edit lyric") }
                    TextButton(onClick = { studio.player.pause(); lyricText = ""; insertingText = true }) { Text("Insert line after") }
                    TextButton(onClick = { studio.player.pause(); studio.stopLoop(); confirmDelete = true }) {
                        Text("Delete line", color = MaterialTheme.colorScheme.error)
                    }
                }
            } else {
                Text("Live lyrics", Modifier.padding(start = 20.dp, top = 10.dp, bottom = 4.dp),
                    style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            }
            LazyColumn(
                state = list,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                itemsIndexed(studio.cues) { index, cue ->
                    val highlighted = index == if (preview) active else studio.selected
                    Surface(
                        onClick = { studio.player.pause(); studio.stopLoop(); studio.select(index); onPreview(false) },
                        color = if (highlighted) Color(0xff203b30) else Color.Transparent,
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Text(cue.time?.let(::timestamp) ?: "— —",
                                Modifier.width(58.dp), style = MaterialTheme.typography.labelMedium,
                                color = if (highlighted) Mint else Quiet)
                            Text(cue.text, Modifier.weight(1f), color = if (highlighted) Color.White else Quiet,
                                fontWeight = if (highlighted) FontWeight.SemiBold else FontWeight.Normal)
                        }
                    }
                }
            }
        }
        PlaybackControls(studio, position, scrub, onScrub = { scrub = it }, onSeek = {
            studio.stopLoop()
            scrub?.let { studio.player.seekTo(it.toLong()) }; scrub = null
        }, preview = preview, onPreview = { showPreview ->
            if (showPreview) studio.stopLoop()
            onPreview(showPreview)
        })
    }

    if (editingText) CueTextDialog("Edit lyric", lyricText, onValueChange = { lyricText = it },
        confirmLabel = "Save", onConfirm = {
            studio.editCueText(studio.selected, lyricText)
            editingText = false
        }, onDismiss = { editingText = false })
    if (insertingText) CueTextDialog("Insert lyric line", lyricText, onValueChange = { lyricText = it },
        confirmLabel = "Insert", onConfirm = {
            studio.insertCueAfter(studio.selected, lyricText)
            insertingText = false
        }, onDismiss = { insertingText = false })
    if (confirmDelete) Confirm("Delete this lyric line?", "Other lyrics and their timestamps will stay in place.",
        "Delete line", { confirmDelete = false; studio.deleteSelectedCue() }, { confirmDelete = false })
}

@Composable
private fun CueTextDialog(
    title: String,
    value: String,
    onValueChange: (String) -> Unit,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { OutlinedTextField(value, onValueChange, modifier = Modifier.fillMaxWidth(), minLines = 2) },
        confirmButton = { TextButton(onClick = onConfirm, enabled = value.isNotBlank()) { Text(confirmLabel) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
private fun PlaybackControls(
    studio: Studio,
    position: Long,
    scrub: Float?,
    onScrub: (Float?) -> Unit,
    onSeek: () -> Unit,
    preview: Boolean,
    onPreview: (Boolean) -> Unit
) {
    Column(Modifier.fillMaxWidth().background(Panel).padding(horizontal = 16.dp, vertical = 8.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(timestamp(scrub?.toLong() ?: position), style = MaterialTheme.typography.labelMedium)
            Text(timestamp(studio.duration), style = MaterialTheme.typography.labelMedium, color = Quiet)
        }
        Slider(
            modifier = Modifier.semantics { contentDescription = "Playback position" },
            value = scrub ?: position.coerceIn(0, studio.duration).toFloat(),
            onValueChange = { onScrub(it) },
            valueRange = 0f..studio.duration.coerceAtLeast(1).toFloat(),
            enabled = studio.ready,
            onValueChangeFinished = onSeek
        )
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween) {
            if (!preview) {
                TextButton(onClick = {
                    studio.changeSpeed(when (studio.speed) { 1f -> .75f; .75f -> .5f; else -> 1f })
                }) { Text("Speed · ${studio.speed}×", color = Quiet) }
            }
            FilledIconButton(
                onClick = {
                    if (studio.playing) studio.player.pause() else {
                        if (studio.player.playbackState == androidx.media3.common.Player.STATE_ENDED) studio.player.seekTo(0)
                        studio.player.play()
                    }
                }, enabled = studio.ready, modifier = Modifier.size(54.dp).semantics {
                    contentDescription = if (studio.playing) "Pause" else "Play"
                },
                colors = IconButtonDefaults.filledIconButtonColors(containerColor = Mint, contentColor = Ink)
            ) { Text(if (studio.playing) "Ⅱ" else "▶", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold) }
            TextButton(onClick = { onPreview(!preview) }) {
                Text(if (preview) "Edit lines" else "Preview synced", color = Mint)
            }
        }
    }
}

@Composable
private fun SyncDock(studio: Studio, preview: Boolean, busy: Boolean, onExport: () -> Unit) {
    val haptic = LocalHapticFeedback.current
    Surface(color = Panel, tonalElevation = 3.dp) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 10.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                if (!preview) {
                    OutlinedButton(onClick = studio::undo, enabled = studio.canUndo,
                        modifier = Modifier.height(54.dp), shape = RoundedCornerShape(16.dp)) { Text("Undo") }
                    Button(
                        onClick = {
                            if (studio.playing) {
                                if (studio.hapticsEnabled) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                studio.mark()
                            } else {
                                studio.player.play()
                            }
                        },
                        enabled = studio.ready && studio.selected < studio.cues.size,
                        modifier = Modifier.weight(1f).height(56.dp), shape = RoundedCornerShape(18.dp)
                    ) {
                        Text(if (studio.playing) "Mark line start" else "Play song",
                            style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    }
                }
                FilledTonalButton(onClick = onExport, enabled = !busy,
                    modifier = Modifier.then(if (preview) Modifier.weight(1f) else Modifier)
                        .height(54.dp), shape = RoundedCornerShape(16.dp)) {
                    Text(if (busy) "Saving…" else "Save LRC")
                }
            }
        }
    }
}

@Composable
private fun Confirm(title: String, message: String, action: String, confirm: () -> Unit, cancel: () -> Unit) {
    AlertDialog(
        onDismissRequest = cancel,
        title = { Text(title) },
        text = { Text(message) },
        confirmButton = { TextButton(onClick = confirm) { Text(action) } },
        dismissButton = { TextButton(onClick = cancel) { Text("Cancel") } }
    )
}
