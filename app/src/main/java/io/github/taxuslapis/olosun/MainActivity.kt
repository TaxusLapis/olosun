package io.github.taxuslapis.olosun

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp

class MainActivity : ComponentActivity() {
    private val daw: Daw by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(SystemBarStyle.dark(Color.TRANSPARENT), SystemBarStyle.dark(Color.TRANSPARENT))
        super.onCreate(savedInstanceState)
        setContent { OlosunTheme { Screen(daw) } }
    }

    override fun onStart() {
        super.onStart()
        if (daw.engineError == "") Engine.setActive(true)
    }

    override fun onStop() {
        super.onStop()
        daw.stop()
        daw.releaseAll()
        daw.keepStates()
        if (daw.engineError == "") Engine.setActive(false)
    }
}

@Composable
private fun Screen(daw: Daw) {
    LaunchedEffect(daw.playing) {
        while (daw.playing) withFrameNanos { daw.tick() }
    }
    var split by rememberSaveable { mutableFloatStateOf(0.42f) } // share of the timeline
    var lower by rememberSaveable { mutableIntStateOf(0) } // 0 piano roll, 1 instrument, 2 mixer, 3 track effects
    val barHeight = 56.dp
    val barPx = with(LocalDensity.current) { barHeight.toPx() }
    val playPanel = daw.playPanel
    // above the play area there is height for one view only, so the timeline becomes a tab there
    var timeline by rememberSaveable { mutableStateOf(false) }
    val tracks = playPanel && timeline
    fun show(view: Int) { lower = view; timeline = false }

    Column(Modifier.fillMaxSize().background(Ground).safeDrawingPadding()) {
        Transport(daw)
        Notice(daw)
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val space = (constraints.maxHeight - barPx).coerceAtLeast(1f)
            val top = with(LocalDensity.current) { (space * split).toDp() }
            Column {
                if (!playPanel) Timeline(daw, Modifier.fillMaxWidth().height(top))
                // the tab bar is also the handle that divides the screen
                Row(
                    Modifier.fillMaxWidth().height(barHeight).background(Bar)
                        .draggable(rememberDraggableState { split = (split + it / space).coerceIn(0.2f, 0.75f) }, Orientation.Vertical, enabled = !playPanel)
                        .padding(horizontal = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (playPanel) TextKey(stringResource(R.string.tracks), on = tracks) { timeline = true }
                    TextKey(stringResource(R.string.piano_roll), on = !tracks && lower == 0) { show(0) }
                    val instrument = when (daw.song.track(daw.trackId)?.kind) {
                        Kind.DRUMS -> R.string.drums
                        Kind.SAMPLER -> R.string.sampler
                        Kind.PLUGIN -> R.string.plugin
                        else -> R.string.synth
                    }
                    TextKey(stringResource(instrument), on = !tracks && lower == 1) {
                        show(1)
                        split = minOf(split, 0.36f) // the knobs need height
                    }
                    TextKey(stringResource(R.string.track_fx), on = !tracks && lower == 3) {
                        show(3)
                        split = minOf(split, 0.36f)
                    }
                    TextKey(stringResource(R.string.mixer), on = !tracks && lower == 2) { show(2) }
                    if (!playPanel) {
                        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                            Box(Modifier.size(48.dp, 4.dp).background(Line))
                        }
                        Spacer(Modifier.width(200.dp))
                    }
                }
                if (tracks) Timeline(daw, Modifier.fillMaxWidth().weight(1f))
                else when (lower) {
                    1 -> {
                        val track = (daw.preview ?: daw.song).track(daw.trackId)
                        if (track?.kind == Kind.DRUMS) DrumPage(daw, track, Modifier.weight(1f))
                        else if (track?.kind == Kind.PLUGIN) PluginPage(daw, track, Modifier.weight(1f))
                        else SynthPage(daw, Modifier.weight(1f))
                    }
                    3 -> FxPage(daw, Modifier.weight(1f))
                    2 -> Mixer(daw, Modifier.weight(1f))
                    else -> PianoRoll(daw, Modifier.weight(1f))
                }
            }
        }
        if (playPanel) PlayPanel(daw, Modifier.fillMaxWidth().height(if (daw.stepEntry) 488.dp else 432.dp))
    }
}

@Composable
private fun Transport(daw: Daw) {
    val song = daw.song
    val notes = stringArrayResource(R.array.note_names)
    var keyMenu by remember { mutableStateOf(false) }
    var scaleMenu by remember { mutableStateOf(false) }
    var designing by rememberSaveable { mutableStateOf(false) }
    var typingTempo by rememberSaveable { mutableStateOf(false) }
    var projects by remember { mutableStateOf(false) }
    @Composable
    fun Keys() {
        val ready = daw.engineError == ""
        IconKey(R.drawable.ic_stop, stringResource(R.string.stop), ready) { daw.stop() }
        IconKey(R.drawable.ic_play, stringResource(R.string.play), ready && !daw.playing, inverted = true) { daw.play() }
        Spacer(Modifier.width(8.dp))
        IconKey(R.drawable.ic_undo, stringResource(R.string.undo), daw.canUndo) { daw.undo() }
        IconKey(R.drawable.ic_redo, stringResource(R.string.redo), daw.canRedo) { daw.redo() }
        Spacer(Modifier.width(8.dp))
        IconKey(R.drawable.ic_minus, stringResource(R.string.slower), song.tempo > 40) {
            daw.edit { it.copy(tempo = it.tempo - 1) }
        }
        TextKey(stringResource(R.string.tempo, song.tempo), Modifier.width(112.dp)) { typingTempo = true }
        IconKey(R.drawable.ic_plus, stringResource(R.string.faster), song.tempo < 240) {
            daw.edit { it.copy(tempo = it.tempo + 1) }
        }
        Spacer(Modifier.width(8.dp))
        val spelling = spell(song.keyRoot, song.scale.mask)
        val german = notes.last() == "H"
        Box {
            TextKey(spelling.name(song.keyRoot, german)) { keyMenu = true }
            DropdownMenu(expanded = keyMenu, onDismissRequest = { keyMenu = false }) {
                notes.forEachIndexed { i, name ->
                    DropdownMenuItem(
                        text = { Text(name) },
                        onClick = { daw.edit { it.copy(keyRoot = i) }; keyMenu = false },
                    )
                }
            }
        }
        Box {
            TextKey(scaleName(song.scale)) { scaleMenu = true }
            DropdownMenu(expanded = scaleMenu, onDismissRequest = { scaleMenu = false }) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.edit_scales)) },
                    onClick = { designing = true; scaleMenu = false },
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.detect_key)) },
                    enabled = song.tracks.any { it.kind != Kind.DRUMS && it.clips.any { c -> c.notes.isNotEmpty() } },
                    onClick = { daw.detectKey(); scaleMenu = false },
                )
                (factoryScales + daw.ownScales).forEach { scale ->
                    DropdownMenuItem(
                        text = { Text(scaleName(scale)) },
                        onClick = { daw.edit { it.copy(scale = scale) }; scaleMenu = false },
                    )
                }
            }
        }
        Spacer(Modifier.width(8.dp))
        TextKey(stringResource(R.string.loop), on = song.loop?.on == true) {
            daw.edit { it.copy(loop = it.loop?.let { l -> l.copy(on = !l.on) } ?: Loop(0, maxOf(it.end(), BAR))) }
        }
        Spacer(Modifier.width(8.dp))
        TextKey(stringResource(if (daw.countingIn) R.string.counting_in else R.string.record), Modifier.width(128.dp), on = daw.recording) { daw.toggleRecording() }
        val grid = when (daw.quantize) { SIXTEENTH -> "1/16"; PPQ / 2 -> "1/8"; PPQ -> "1/4"; else -> stringResource(R.string.off) }
        TextKey(stringResource(R.string.quantize, grid)) { daw.cycleQuantize() }
        TextKey(stringResource(R.string.play_panel), on = daw.playPanel) { daw.togglePlayPanel() }
    }
    Row(
        Modifier.fillMaxWidth().height(64.dp).background(Bar).padding(horizontal = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier.weight(1f).horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) { Keys() }
        TextKey(daw.project) { projects = true }
    }
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("audio/wav")) { uri ->
        if (uri != null) daw.export(uri)
    }
    if (projects) Projects(daw, export = { projects = false; exporter.launch("${daw.project}.wav") }) { projects = false }
    if (daw.exporting) {
        AlertDialog(onDismissRequest = {}, confirmButton = {}, title = { Text(stringResource(R.string.exporting)) })
    }
    if (designing) ScaleDialog(daw) { designing = false }
    if (typingTempo) TempoDialog(daw) { typingTempo = false }
}

/** Major and minor are translated; the other scales keep their names from Live. */
@Composable
private fun scaleName(scale: MusicScale) = when (scale) {
    MAJOR -> stringResource(R.string.major)
    MINOR -> stringResource(R.string.minor)
    else -> scale.name
}

@Composable
private fun TempoDialog(daw: Daw, close: () -> Unit) {
    var typed by rememberSaveable { mutableStateOf(daw.song.tempo.toString()) }
    val bpm = typed.toIntOrNull()?.takeIf { it in 40..240 }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(R.string.tempo_title)) },
        text = {
            OutlinedTextField(
                typed, { typed = it.filter(Char::isDigit).take(3) }, singleLine = true, isError = bpm == null,
                supportingText = { Text("40 – 240 BPM") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            )
        },
        confirmButton = {
            TextButton(onClick = { daw.edit { it.copy(tempo = bpm!!) }; close() }, enabled = bpm != null) { Text("OK") }
        },
        dismissButton = { TextButton(onClick = close) { Text(stringResource(R.string.cancel)) } },
    )
}

/** One line under the transport for what is loading or went wrong. */
@Composable
private fun Notice(daw: Daw) {
    val error = daw.engineError
    val problem = daw.problem
    val text = when {
        problem != null -> stringResource(problem)
        error == null -> stringResource(R.string.loading)
        daw.loadingPlugin -> stringResource(R.string.plugin_loading)
        error != "" -> stringResource(R.string.failed, error)
        else -> return
    }
    val serious = problem != null || !error.isNullOrEmpty()
    Text(
        text,
        Modifier.fillMaxWidth().background(RowLight).clickable(enabled = problem != null) { daw.problem = null }
            .padding(horizontal = 16.dp, vertical = 8.dp),
        color = if (serious) Accent else Ink,
    )
}

@Composable
private fun Projects(daw: Daw, export: () -> Unit, close: () -> Unit) {
    var names by remember { mutableStateOf(daw.projects()) }
    var fresh by rememberSaveable { mutableStateOf("") }
    var doomed by remember { mutableStateOf<String?>(null) }
    val suggestion = stringResource(R.string.new_project_name)

    doomed?.let { name ->
        AlertDialog(
            onDismissRequest = { doomed = null },
            title = { Text(stringResource(R.string.delete_project, name)) },
            text = { Text(stringResource(R.string.delete_project_text)) },
            confirmButton = {
                TextButton(onClick = { daw.delete(name); names = names - name; doomed = null }) {
                    Text(stringResource(R.string.delete), color = Accent)
                }
            },
            dismissButton = { TextButton(onClick = { doomed = null }) { Text(stringResource(R.string.cancel)) } },
        )
        return
    }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(R.string.projects)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                LazyColumn(Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    items(names, key = { it }) { name ->
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextKey(name, Modifier.weight(1f), on = name == daw.project) { daw.open(name); close() }
                            if (name != daw.project) {
                                IconKey(R.drawable.ic_delete, stringResource(R.string.delete)) { doomed = name }
                            }
                        }
                    }
                }
                OutlinedTextField(
                    fresh, { fresh = it }, Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text(stringResource(R.string.new_project)) }, placeholder = { Text(suggestion) },
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { daw.create(ProjectStore.cleanName(fresh) ?: suggestion); close() }) {
                Text(stringResource(R.string.create))
            }
        },
        dismissButton = {
            TextButton(onClick = export, enabled = daw.engineError == "" && !daw.loadingPlugin && daw.song.end() > 0) {
                Text(stringResource(R.string.export_wav))
            }
            TextButton(onClick = close) { Text(stringResource(R.string.close)) }
        },
    )
}
