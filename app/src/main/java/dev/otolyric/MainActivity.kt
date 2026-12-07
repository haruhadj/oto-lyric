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

private val Mint = Color(0xffafc1ff)
private val Ink = Color(0xff0e1015)
private val Panel = Color(0xff191c25)
private val Quiet = Color(0xffa1a8b9)

private enum class Destination { Home, Studio, Library, Settings }

class MainActivity : ComponentActivity() {
    private val studio by lazy { ViewModelProvider(this)[Studio::class.java] }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = android.graphics.Color.rgb(14, 16, 21)
        window.navigationBarColor = android.graphics.Color.rgb(14, 16, 21)
        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = Mint,
                    onPrimary = Ink,
                    primaryContainer = Color(0xff303950),
                    onPrimaryContainer = Color(0xffe2e7ff),
                    secondary = Color(0xff86c6aa),
                    background = Ink,
                    surface = Panel,
                    onSurface = Color(0xfff4f4f5),
                    onBackground = Color(0xfff4f4f5),
                    surfaceVariant = Color(0xff272b37),
                    onSurfaceVariant = Quiet,
                    outline = Color(0xff51586a)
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
    var destination by rememberSaveable { mutableStateOf(Destination.Home) }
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
    var pendingExport by rememberSaveable { mutableStateOf<List<String>?>(null) }
    var chooseAudioFolder by rememberSaveable { mutableStateOf(false) }
    var requestAllFiles by rememberSaveable { mutableStateOf(false) }

    fun prepareExport(request: ExportRequest) {
        busy = true
        scope.launch {
            runCatching { withContext(Dispatchers.IO) { request.existing(context) } }
                .onSuccess { existing ->
                    busy = false
                    if (existing == null) saveFile(request, null) else replacement = request to existing
                }
                .onFailure { busy = false; studio.error = "Could not access the audio folder." }
        }
    }

    fun continueExport(allowPermissionPrompt: Boolean) {
        val pending = pendingExport ?: return
        val audio = Uri.parse(pending[0])
        val request = ExportRequest(Uri.EMPTY, pending[1], pending[2])
        busy = true
        scope.launch {
            val (local, granted) = withContext(Dispatchers.IO) {
                runCatching { localAudioFolder(context, audio) }.getOrNull() to grantedAudioFolder(context, audio)
            }
            busy = false
            when {
                local != null && android.os.Build.VERSION.SDK_INT >= 30 && android.os.Environment.isExternalStorageManager() &&
                    java.io.File(requireNotNull(local.path)).let { it.isDirectory && it.canWrite() } -> {
                    pendingExport = null
                    prepareExport(request.copy(folder = local))
                }
                granted != null -> {
                    pendingExport = null
                    prepareExport(request.copy(folder = granted))
                }
                local != null && allowPermissionPrompt && android.os.Build.VERSION.SDK_INT >= 30 &&
                    !android.os.Environment.isExternalStorageManager() -> requestAllFiles = true
                else -> chooseAudioFolder = true
            }
        }
    }

    val storageAccess = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        continueExport(allowPermissionPrompt = false)
    }

    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        val pending = pendingExport
        pendingExport = null
        if (uri != null && pending != null) {
            busy = true
            scope.launch {
                runCatching {
                    withContext(Dispatchers.IO) {
                        require(isAudioParent(context, uri, Uri.parse(pending[0]))) {
                            "Select the folder that directly contains the audio file."
                        }
                        context.contentResolver.takePersistableUriPermission(uri,
                            android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                    }
                }.onSuccess {
                    busy = false
                    prepareExport(ExportRequest(uri, pending[1], pending[2]))
                }.onFailure {
                    busy = false
                    studio.error = it.message ?: "Could not access the audio folder."
                }
            }
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            if (destination == Destination.Studio && studio.cues.isNotEmpty() && !studio.audioUnavailable) {
                SyncDock(studio, preview, busy, onExport = {
                    val invalid = firstInvalid(studio.cues)
                    if (invalid >= 0) {
                        studio.player.pause()
                        preview = false
                        studio.select(invalid)
                        studio.error = "Line ${invalid + 1} needs a timestamp later than the preceding line."
                    } else if (!busy) {
                        val audio = Uri.parse(studio.source)
                        val request = ExportRequest(Uri.EMPTY, lyricFilename(studio.name), renderSong(studio.cues,
                            studio.player.mediaMetadata.title?.toString()?.takeIf { it.isNotBlank() }
                                ?: lyricFilename(studio.name).removeSuffix(".lrc"),
                            studio.player.mediaMetadata.artist?.toString()?.takeIf { it.isNotBlank() } ?: "Unknown Artist"))
                        pendingExport = listOf(audio.toString(), request.filename, request.lyrics)
                        continueExport(allowPermissionPrompt = true)
                    }
                })
            } else AppNavigation(destination) { destination = it }
        }
    ) { insets ->
        Column(Modifier.fillMaxSize().padding(insets).imePadding()) {
            if (destination == Destination.Studio && studio.cues.isNotEmpty() && !studio.audioUnavailable) {
                EditorHeader(studio, preview, onPreview = { studio.stopLoop(); preview = !preview },
                    onHome = { studio.player.pause(); studio.stopLoop(); destination = Destination.Home },
                    onLibrary = { studio.player.pause(); destination = Destination.Library }, onSettings = { studio.player.pause(); destination = Destination.Settings },
                    onImport = { studio.player.pause(); studio.stopLoop(); preview = false; pickLrc.launch(arrayOf("text/*", "application/octet-stream")) },
                    onNewSong = { confirmNew = true })
            } else Header(studio.name, destination,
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
                Destination.Home -> Home(studio,
                    onChooseSong = { pickSong.launch(arrayOf("audio/*")) },
                    onResume = { source -> studio.resumeDraft(source); destination = Destination.Studio },
                    onDrafts = { destination = Destination.Library })
                Destination.Studio -> when {
                    studio.name.isEmpty() -> Welcome { pickSong.launch(arrayOf("audio/*")) }
                    studio.audioUnavailable -> MissingAudio { relinking = true; pickSong.launch(arrayOf("audio/*")) }
                    studio.cues.isEmpty() -> LyricsSetup(studio, onImportLrc = {
                        studio.player.pause()
                        studio.stopLoop()
                        pickLrc.launch(arrayOf("text/*", "application/octet-stream"))
                    }, importing = importing)
                    else -> key(studio.source) { SyncStudio(studio, preview) }
                }
                Destination.Library -> Library(studio,
                    onResume = { source -> studio.resumeDraft(source); destination = Destination.Studio },
                    onChooseSong = { pickSong.launch(arrayOf("audio/*")) },
                    onDelete = studio::clearDraft)
                Destination.Settings -> Settings(studio)
            }
        }
    }

    BackHandler(enabled = destination != Destination.Home) {
        if (destination == Destination.Studio && preview) preview = false
        else {
            studio.player.pause()
            studio.stopLoop()
            destination = Destination.Home
        }
    }

    if (requestAllFiles) Confirm(
        title = "Allow file access",
        message = "Allow access to manage files so Oto-Lyric can save LRC files next to your audio without choosing each folder.",
        action = "Open settings",
        confirm = {
            requestAllFiles = false
            val intent = android.content.Intent(android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                Uri.parse("package:${context.packageName}"))
            runCatching { storageAccess.launch(intent) }
                .onFailure { continueExport(allowPermissionPrompt = false) }
        },
        cancel = { requestAllFiles = false; continueExport(allowPermissionPrompt = false) }
    )
    if (chooseAudioFolder) Confirm(
        title = "Choose the audio folder",
        message = "To save the LRC beside your audio, select the folder containing ${studio.name} and allow access.",
        action = "Choose folder",
        confirm = {
            chooseAudioFolder = false
            pickFolder.launch(pendingExport?.firstOrNull()?.let { audioFolderHint(context, Uri.parse(it)) })
        },
        cancel = { chooseAudioFolder = false; pendingExport = null }
    )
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
                    Destination.Home -> "HOME"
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
                        Destination.Home -> "Home"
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
            Destination.Home -> {
                val path = androidx.compose.ui.graphics.Path().apply {
                    moveTo(size.width * .1f, size.height * .46f)
                    lineTo(size.width * .5f, size.height * .12f)
                    lineTo(size.width * .9f, size.height * .46f)
                    lineTo(size.width * .9f, size.height * .88f)
                    lineTo(size.width * .1f, size.height * .88f)
                    close()
                }
                drawPath(path, tint, style = androidx.compose.ui.graphics.drawscope.Stroke(stroke, join = androidx.compose.ui.graphics.StrokeJoin.Round))
            }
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
private fun Home(studio: Studio, onChooseSong: () -> Unit, onResume: (String) -> Unit, onDrafts: () -> Unit) {
    val recent = studio.drafts.firstOrNull()
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Your lyrics, in time.", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
            Text("Choose a song and sync each line as you listen.", color = Quiet)
        }
        Button(onClick = onChooseSong, modifier = Modifier.fillMaxWidth().heightIn(min = 60.dp),
            shape = RoundedCornerShape(16.dp)) { Text("Choose a song", style = MaterialTheme.typography.titleMedium) }
        if (recent != null) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Continue syncing", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                TextButton(onClick = onDrafts) { Text("All drafts") }
            }
            Surface(color = Panel, shape = RoundedCornerShape(20.dp)) {
                Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    SongPanel(recent.name, if (recent.total == 0) "Add lyrics to get started" else "${recent.completed} of ${recent.total} lines timed")
                    if (recent.total > 0) LinearProgressIndicator(
                        progress = { recent.completed.toFloat() / recent.total }, modifier = Modifier.fillMaxWidth())
                    OutlinedButton(onClick = { onResume(recent.source) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                        Text("Resume draft")
                    }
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
        var configure by remember { mutableStateOf(false) }
        TextButton(onClick = { configure = true }) { Text("Reaction compensation · ${studio.compensation} ms") }
        if (configure) OffsetDialog("Reaction compensation", studio.compensation.toString(), true,
            onApply = { studio.setReactionOffset(it); configure = false }, onDismiss = { configure = false })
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
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val pickText = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            runCatching { withContext(Dispatchers.IO) {
                context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                    ?: error("Could not read lyrics.")
            } }.onSuccess { studio.editSetupText(listOf(studio.lyrics, it).filter(String::isNotBlank).joinToString("\n")) }
                .onFailure { studio.error = "Could not import text." }
        }
    }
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
        OutlinedButton(onClick = { pickText.launch(arrayOf("text/*")) }) { Text("Import plain text") }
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
internal fun CueTextDialog(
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
internal fun Confirm(title: String, message: String, action: String, confirm: () -> Unit, cancel: () -> Unit) {
    AlertDialog(
        onDismissRequest = cancel,
        title = { Text(title) },
        text = { Text(message) },
        confirmButton = { TextButton(onClick = confirm) { Text(action) } },
        dismissButton = { TextButton(onClick = cancel) { Text("Cancel") } }
    )
}
