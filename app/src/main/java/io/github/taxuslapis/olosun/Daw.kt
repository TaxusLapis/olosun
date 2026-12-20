package io.github.taxuslapis.olosun

import android.app.Application
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import java.io.File
import java.util.concurrent.Executors
import kotlin.concurrent.thread

/** Everything the screen shows; survives configuration changes. */
class Daw(app: Application) : AndroidViewModel(app) {
    private val store = ProjectStore(File(app.filesDir, "projects"))
    private val prefs = app.getSharedPreferences("olosun", 0)
    private val disk = Executors.newSingleThreadExecutor() // one thread keeps saves in order
    private var history = History(Song())
    private var sent: List<List<Event>>? = null
    private val sentSounds = arrayOfNulls<Sound>(MAX_TRACKS)

    var project by mutableStateOf("")
        private set
    var song by mutableStateOf(Song())
        private set
    /** The song as a finger is changing it, so drawings follow before the edit is made. */
    var preview by mutableStateOf<Song?>(null)
        private set
    var canUndo by mutableStateOf(false)
        private set
    var canRedo by mutableStateOf(false)
        private set
    var trackId by mutableIntStateOf(0)
    var clipId by mutableIntStateOf(0)

    var playing by mutableStateOf(false)
        private set
    var position by mutableIntStateOf(0)
        private set
    var startTick by mutableIntStateOf(0)

    /** null while the synth loads, empty when ready, otherwise what went wrong. */
    var engineError by mutableStateOf<String?>(null)
        private set
    var problem by mutableStateOf<Int?>(null)

    init {
        val last = prefs.getString("project", null)
        val loaded = last?.let { name ->
            runCatching { store.load(name) }
                .onFailure { Log.e("Olosun", "cannot open $name", it); problem = R.string.open_failed }
                .getOrNull()
        }
        if (last != null && loaded != null) show(last, loaded) else create(app.getString(R.string.new_project_name))
        thread {
            val error = runCatching { Engine.start() }.getOrElse { it.message ?: it.toString() }
            Log.i("Olosun", error ?: "synth ready")
            app.mainExecutor.execute {
                engineError = error.orEmpty()
                // a stream from an earlier screen may still be paused
                if (error == null) Engine.setActive(true)
                sync()
            }
        }
    }

    private fun show(name: String, loaded: Song) {
        stop()
        history = History(loaded)
        project = name
        prefs.edit().putString("project", name).apply()
        startTick = 0
        position = 0
        trackId = loaded.tracks.firstOrNull()?.id ?: 0
        clipId = loaded.tracks.firstOrNull()?.clips?.firstOrNull()?.id ?: 0
        publish()
    }

    fun projects(): List<String> = (listOf(project) + store.names()).distinct()

    fun open(name: String) {
        if (name == project) return
        runCatching { store.load(name) }
            .onSuccess { show(name, it) }
            .onFailure { Log.e("Olosun", "cannot open $name", it); problem = R.string.open_failed }
    }

    /** Never overwrites: a taken name gets a number. */
    fun create(name: String) {
        val base = ProjectStore.cleanName(name) ?: return
        val taken = store.names().map { it.lowercase() }.toSet()
        val free = generateSequence(1) { it + 1 }.map { if (it == 1) base else "$base $it" }
            .first { it.lowercase() !in taken }
        val app = getApplication<Application>()
        show(
            free,
            Song().addTrack(app.getString(R.string.synth), Kind.INSTRUMENT)
                .addTrack(app.getString(R.string.drums), Kind.DRUMS),
        )
        save()
    }

    fun delete(name: String) {
        if (name == project) return
        disk.execute { if (!store.delete(name)) problem = R.string.delete_failed }
    }

    fun edit(change: (Song) -> Song) {
        preview = null
        val before = history.song
        history.edit(change)
        if (history.song == before) return
        publish()
        save()
    }

    fun undo() { history.undo(); publish(); save() }
    fun redo() { history.redo(); publish(); save() }

    private fun publish() {
        preview = null
        song = history.song
        canUndo = history.canUndo
        canRedo = history.canRedo
        sync()
    }

    private fun save() {
        val name = project
        val current = history.song
        disk.execute {
            runCatching { store.save(name, current) }
                .onFailure { Log.e("Olosun", "cannot save $name", it); problem = R.string.save_failed }
        }
    }

    private fun sync() {
        if (engineError != "") return
        Engine.setTempo(song.tempo)
        val loop = song.loop?.takeIf { it.on }
        Engine.setLoop(loop?.start ?: 0, loop?.end ?: 0)
        push(song)
        // Drum tracks stay silent until the drum sampler exists (step 3).
        val events = song.tracks.map { if (it.kind == Kind.DRUMS) emptyList() else it.events() }
        // Sending notes releases held ones, so only send real changes.
        if (events != sent) {
            sent = events
            Engine.setTracks(events)
        }
    }

    /** Lets a fader be heard while it moves; the edit follows on release. */
    fun hear(change: (Song) -> Song) {
        val next = change(song)
        preview = next
        if (engineError == "") push(next)
    }

    /** Levels and sounds; track i is engine track i. */
    private fun push(state: Song) {
        for (i in 0 until MAX_TRACKS) {
            val track = state.tracks.getOrNull(i)
            val (left, right) = track?.let { state.gain(it) } ?: (0f to 0f)
            Engine.setGain(i, left, right)
            val sound = track?.sound ?: continue
            val old = sentSounds[i]
            if (old == sound) continue
            sentSounds[i] = sound
            if (old?.params != sound.params) Engine.setParams(i, sound.params.toFloatArray())
            if (old?.wave1 != sound.wave1) Engine.setWave(i, 0, sound.wave1?.samples)
            if (old?.wave2 != sound.wave2) Engine.setWave(i, 1, sound.wave2?.samples)
        }
    }

    /** Reads a WAV file chosen by the user and puts it on an oscillator of [track]. */
    fun loadWave(track: Int, oscillator: Int, uri: Uri) {
        val app = getApplication<Application>()
        thread {
            val result = runCatching {
                val name = app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                    ?.use { if (it.moveToFirst()) it.getString(0) else null } ?: "WAV"
                val bytes = app.contentResolver.openInputStream(uri)!!.use { it.readNBytes(MAX_WAVE_BYTES + 1) }
                require(bytes.size <= MAX_WAVE_BYTES) { "file too large" }
                readWave(name, bytes)
            }
            app.mainExecutor.execute {
                result.onFailure { Log.w("Olosun", "cannot load waveform", it); problem = R.string.wave_failed }
                result.onSuccess { wave ->
                    edit { song ->
                        song.updateTrack(track) {
                            val kind = if (oscillator == 0) SynthParam.OSC1_WAVE else SynthParam.OSC2_WAVE
                            val sound = it.sound.with(kind, 4f)
                            it.copy(sound = if (oscillator == 0) sound.copy(wave1 = wave) else sound.copy(wave2 = wave))
                        }
                    }
                }
            }
        }
    }

    fun preview(pitch: Int) {
        val index = song.tracks.indexOfFirst { it.id == trackId }
        if (engineError == "" && index >= 0 && song.tracks[index].kind == Kind.INSTRUMENT) Engine.preview(index, pitch)
    }

    fun play() {
        if (engineError != "") return
        Engine.play(startTick)
        position = startTick
        playing = true
    }

    fun stop() {
        if (engineError == "") Engine.stop()
        playing = false
        position = startTick
    }

    /** Called once per frame while playing. */
    fun tick() {
        if (!playing) return // a frame already scheduled when stop() ran
        position = Engine.position()
        if (song.loop?.takeIf { it.on }?.let { position < it.end } == true) return // plays until stopped
        if (position >= maxOf(song.end(), startTick + BAR)) stop()
    }

    fun setStart(tick: Int) {
        startTick = tick.coerceAtLeast(0) / BAR * BAR
        if (playing) play() else position = startTick
    }

    override fun onCleared() {
        disk.shutdown()
    }
}
