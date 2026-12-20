package io.github.taxuslapis.olosun

import android.app.Application
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import java.io.File
import java.util.concurrent.Executors
import kotlin.concurrent.thread

private const val PLUGIN = "clack_plugin_polysynth.wasm"

/** Everything the screen shows; survives configuration changes. */
class Daw(app: Application) : AndroidViewModel(app) {
    private val store = ProjectStore(File(app.filesDir, "projects"))
    private val prefs = app.getSharedPreferences("olosun", 0)
    private val disk = Executors.newSingleThreadExecutor() // one thread keeps saves in order
    private var history = History(Song())
    private var sent: List<List<Event>>? = null

    var project by mutableStateOf("")
        private set
    var song by mutableStateOf(Song())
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
            val plugin = File(app.filesDir, PLUGIN)
            val error = runCatching {
                app.assets.open(PLUGIN).use { input -> plugin.outputStream().use { input.copyTo(it) } }
                Engine.start(plugin.path, app.cacheDir.path)
            }.getOrElse { it.message ?: it.toString() }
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
        val before = history.song
        history.edit(change)
        if (history.song == before) return
        publish()
        save()
    }

    fun undo() { history.undo(); publish(); save() }
    fun redo() { history.redo(); publish(); save() }

    private fun publish() {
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
        for (i in 0 until MAX_TRACKS) {
            val (left, right) = song.tracks.getOrNull(i)?.let { song.gain(it) } ?: (0f to 0f)
            Engine.setGain(i, left, right)
        }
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
        if (engineError != "") return
        val preview = change(song)
        preview.tracks.forEachIndexed { i, t ->
            val (left, right) = preview.gain(t)
            Engine.setGain(i, left, right)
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
