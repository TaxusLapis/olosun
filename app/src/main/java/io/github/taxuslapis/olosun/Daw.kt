package io.github.taxuslapis.olosun

import android.app.Application
import android.net.Uri
import android.os.SystemClock
import android.provider.OpenableColumns
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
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
    private val sentTracks = arrayOfNulls<Track>(MAX_TRACKS)
    private val sentSamples = HashSet<String>() // handed to the engine already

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

    /** The chord path, oldest first; kept while the app runs. */
    var path by mutableStateOf(emptyList<Played>())
        private set
    var tapped: List<Node>? = null // where the lattice was last touched
    private var strikes = 0
    private var enteredStrikes = 0
    /** While on, what is tapped also goes into the marked step of the sequencer. */
    var stepEntry by mutableStateOf(false)
        private set
    var stepMark by mutableIntStateOf(0)
    var stepLength by mutableIntStateOf(PPQ) // of new steps
        private set
    private val stepNotes = sortedSetOf<Int>()
    /** Keys held down right now, by finger, hold or MIDI keyboard. */
    var sounding by mutableStateOf(emptySet<Int>())
        private set
    /** Hold: a tapped note stays until it is tapped again. */
    var hold by mutableStateOf(false)
        private set
    private val latched = HashSet<Int>()
    var recording by mutableStateOf(false)
        private set
    /** Grid recorded starts move to, in ticks; 1 = as played. */
    var quantize by mutableIntStateOf(prefs.getInt("quantize", 1))
        private set
    var playPanel by mutableStateOf(prefs.getBoolean("playPanel", false))
        private set
    var countingIn by mutableStateOf(false)
        private set
    /** Recorded and released but not yet in a clip, with the track they belong to. */
    val takes = mutableStateListOf<Pair<Int, Take>>()

    private class Held(val engineTrack: Int, val trackId: Int, var start: Int?, val velocity: Float, var holders: Int = 1)
    private val held = HashMap<Int, Held>()
    private var lastTick = 0
    private var wrapped = false // the loop has jumped back since play
    private val scaleStore = ScaleStore(File(app.filesDir, "scales"))
    var ownScales by mutableStateOf(emptyList<MusicScale>())
        private set
    private val midi: MidiInput

    /** A plugin instance in memory: one per track. */
    private class Loaded(val id: String, val handle: Long, val params: List<PluginParam>, val view: AapView?, restored: Boolean) {
        val since = SystemClock.elapsedRealtime()
        val page = Engine.pageUri(handle).isNotEmpty().also { Engine.pageClose(handle) }
        // NaN: wherever its stored state put it, so the song's value has to be sent
        val applied = DoubleArray(params.size) { if (restored) Double.NaN else params[it].preset.toDouble() }
        var shown = false // its own screen was open since its state was last kept
    }
    private val pluginFiles = PluginFiles(File(app.filesDir, "plugins"))
    private val instances = mutableStateMapOf<Int, Loaded>() // by track id
    private val sentPlugins = LongArray(MAX_TRACKS) { -1 } // -1: unknown, the engine outlives this object
    private val asked = HashSet<Pair<Int, String>>() // being loaded, or failed
    private val loader = Executors.newSingleThreadExecutor()
    private var loads by mutableIntStateOf(0)
    val loadingPlugin get() = loads > 0

    /** The knobs of the track's plugin, null while it is not loaded. */
    fun pluginParams(track: Track): List<PluginParam>? = instances[track.id]?.takeIf { it.id == track.plugin?.id }?.params

    /** Whether the track's plugin brings a screen of its own. */
    fun hasScreen(track: Track): Boolean =
        instances[track.id]?.takeIf { it.id == track.plugin?.id }?.let { it.page || it.view != null } == true

    /** The view an installed plugin brings, null for a page or none. */
    fun pluginView(track: Track): AapView? = instances[track.id]?.takeIf { it.id == track.plugin?.id }?.view

    /** A second handle on the track's plugin for its page, 0 while there is none. The caller frees it. */
    fun sharePlugin(track: Track): Long =
        instances[track.id]?.takeIf { it.id == track.plugin?.id }?.let { Engine.sharePlugin(it.handle) } ?: 0L

    private val turned = HashMap<Int, HashMap<Long, Double>>() // by track id, not yet in the song

    private fun withTurned(state: Song): Song = turned.entries.fold(state) { song, (track, values) ->
        song.updateTrack(track) { t -> t.copy(plugin = t.plugin?.let { it.copy(params = it.params + values) }) }
    }

    /** Takes over what the plugin turned on its own page; [keepTurned] makes it an edit. True if there was anything. */
    fun followPlugin(track: Track): Boolean {
        val plugin = instances[track.id] ?: return false
        plugin.shown = true
        val changed = Engine.pluginChanged(plugin.handle)
        for (i in changed.indices step 2) {
            val index = changed[i].toInt()
            plugin.applied[index] = changed[i + 1]  // the plugin has it already
            turned.getOrPut(track.id) { HashMap() }[plugin.params[index].id] = changed[i + 1]
        }
        if (changed.isEmpty()) return false
        hear(::withTurned)
        return true
    }

    fun keepTurned() {
        if (turned.isEmpty()) return
        edit(::withTurned)
        turned.clear()
    }

    /** Stores what plugins remember beyond their knobs; only their own screens can change that. */
    fun keepStates() = instances.forEach { (track, plugin) ->
        if (!plugin.shown) return@forEach
        plugin.shown = false
        val handle = Engine.sharePlugin(plugin.handle)
        val name = project
        // on the thread that loads plugins, so that one loaded later finds it
        loader.execute {
            runCatching { Engine.pluginState(handle)?.let { store.saveState(name, track, plugin.id, it) } }
                .onFailure { Log.e("Olosun", "cannot keep the state of ${plugin.id}", it) }
            Engine.freePlugin(handle)
        }
    }

    /** null while the synth loads, empty when ready, otherwise what went wrong. */
    var engineError by mutableStateOf<String?>(null)
        private set
    var problem by mutableStateOf<Int?>(null)
    /** true while the song is being written to a file; nothing else may touch the engine then. */
    var exporting by mutableStateOf(false)
        private set

    init {
        val last = prefs.getString("project", null)
        val loaded = last?.let { name ->
            runCatching { store.load(name) }
                .onFailure { Log.e("Olosun", "cannot open $name", it); problem = R.string.open_failed }
                .getOrNull()
        }
        if (last != null && loaded != null) show(last, loaded) else create(app.getString(R.string.new_project_name))
        ownScales = scaleStore.all()
        AapPlugins.gone = { ids -> app.mainExecutor.execute { appGone(ids) } }
        midi = MidiInput(app) { pitch, velocity ->
            if (velocity == 0) release(pitch)
            else {
                if (stepEntry) stepNotes += pitch
                press(pitch, velocity / 127f)
            }
        }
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
        keepStates()
        stop()
        releaseAll()
        stepNotes.clear()
        turned.clear()
        path = emptyList()
        stepMark = loaded.steps.size
        history = History(loaded)
        project = name
        // the old project's recordings are no longer needed
        if (engineError == "") Engine.clearSamples()
        sentSamples.clear()
        sentTracks.fill(null)
        // track ids repeat from project to project
        sentPlugins.fill(-1)
        instances.values.forEach { Engine.freePlugin(it.handle) }
        instances.clear()
        asked.clear()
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
        // held keys know their instrument by its place; let them go before the tracks move
        val moved = history.song.tracks.map { it.id } != song.tracks.map { it.id }
        if (moved) releaseAll()
        val before = song
        song = history.song
        if (moved) tracksMoved(before)
        canUndo = history.canUndo
        canRedo = history.canRedo
        sync()
    }

    private fun tracksMoved(before: Song) {
        if (song.track(trackId) == null) {
            val track = song.selected(trackId, before)
            trackId = track?.id ?: 0
            clipId = track?.clips?.firstOrNull()?.id ?: 0
        }
        // a plugin that failed may be tried again when its track comes back
        if (!loadingPlugin) asked.removeAll { song.track(it.first) == null }
        if ((problem == R.string.aap_failed || problem == R.string.plugin_failed) &&
            song.tracks.none { it.kind == Kind.PLUGIN && it.id !in instances }
        ) problem = null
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
        val events = song.tracks.map { it.events() }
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

    /** Levels, instruments and effects; track i is engine track i. */
    private fun push(state: Song) {
        Engine.setCeiling(state.limiter)
        for (i in 0 until MAX_TRACKS) {
            val track = state.tracks.getOrNull(i)
            val plugin = track?.let(::instance)
            if (sentPlugins[i] != (plugin?.handle ?: 0L)) {
                sentPlugins[i] = plugin?.handle ?: 0L
                Engine.setPlugin(i, sentPlugins[i])
            }
            if (plugin != null) turn(plugin, track.plugin!!)
            // a plugin track is silent until its plugin is there
            val silent = track?.kind == Kind.PLUGIN && plugin == null
            val (left, right) = track?.takeUnless { silent }?.let { state.gain(it) } ?: (0f to 0f)
            Engine.setGain(i, left, right)
            if (track == null) continue
            val old = sentTracks[i]
            if (old == track) continue
            sentTracks[i] = track
            if (old?.kind != track.kind) Engine.setDrums(i, track.kind == Kind.DRUMS)
            val sound = track.sound
            if (old?.sound?.params != sound.params) Engine.setParams(i, sound.params.toFloatArray())
            if (old == null || old.sound.wave1 != sound.wave1) Engine.setWave(i, 0, sound.wave1?.samples)
            if (old == null || old.sound.wave2 != sound.wave2) Engine.setWave(i, 1, sound.wave2?.samples)
            if (old?.fx != track.fx) Engine.setFx(i, track.fx.toFloatArray())
            if (old?.kit != track.kit) {
                Engine.setPads(i, track.kit.flatMap { it.params }.toFloatArray())
                track.kit.forEachIndexed { pad, p ->
                    if (old == null || old.kit[pad].sample != p.sample) {
                        p.sample?.let(::hand)
                        Engine.setPadSample(i, pad, p.sample?.id.orEmpty())
                    }
                }
            }
            if (old == null || old.kind != track.kind || old.zones != track.zones) {
                val zones = track.zones.takeIf { track.kind == Kind.SAMPLER }
                zones?.forEach { hand(it.sample) }
                Engine.setZones(
                    i, zones?.map { it.sample.id }?.toTypedArray(),
                    zones.orEmpty().flatMap { it.params }.toFloatArray(),
                )
            }
        }
    }

    private fun turn(plugin: Loaded, ref: PluginRef) {
        plugin.params.forEachIndexed { i, param ->
            val value = ref.params[param.id] ?: param.preset.toDouble()
            if (value != plugin.applied[i]) {
                plugin.applied[i] = value
                Engine.setPluginParam(plugin.handle, i, value)
            }
        }
    }

    /** The instance for a plugin track; loads it in the background the first time and returns null until then. */
    private fun instance(track: Track): Loaded? {
        val ref = track.plugin?.takeIf { track.kind == Kind.PLUGIN } ?: return null
        instances[track.id]?.takeIf { it.id == ref.id }?.let { return it }
        if (!asked.add(track.id to ref.id)) return null
        val installed = isAapId(ref.id)
        val failed = if (installed) R.string.aap_failed else R.string.plugin_failed
        if (!installed && !pluginFiles.has(ref.id)) {
            problem = failed
            return null
        }
        val from = project
        val app = getApplication<Application>()
        loads++
        loader.execute {
            var error = "no audio"
            val state = runCatching { store.loadState(from, track.id, ref.id) }
                .onFailure { Log.w("Olosun", "cannot read the state of ${ref.name}", it) }.getOrNull()
            val handle = runCatching {
                if (installed) AapPlugins.load(app, ref.id, state)
                else Engine.loadPlugin(pluginFiles.folder(ref.id).path, app.cacheDir.path, state)
            }.onFailure { error = it.toString() }.getOrDefault(0L)
            if (handle != 0L) error = Engine.pluginError(handle)
            val params = if (error.isEmpty()) {
                val names = Engine.pluginNames(handle)
                val ranges = Engine.pluginRanges(handle)
                names.mapIndexed { i, name ->
                    val r = ranges.copyOfRange(5 * i, 5 * i + 5)
                    PluginParam(r[0].toLong(), name, r[1], r[2], r[3], r[4] != 0.0)
                }
            } else emptyList()
            val view = if (installed && error.isEmpty()) AapPlugins.view(app, ref.id, handle) else null
            app.mainExecutor.execute {
                loads--
                if (error.isNotEmpty()) {
                    Log.w("Olosun", "cannot load plugin ${ref.name}: $error")
                    if (handle != 0L) Engine.freePlugin(handle)
                    if (project == from) problem = failed
                } else if (project != from) {
                    asked.remove(track.id to ref.id)
                    Engine.freePlugin(handle)
                } else {
                    asked.remove(track.id to ref.id)
                    Log.i("Olosun", "plugin ready: ${ref.name}, ${params.size} knobs")
                    instances.put(track.id, Loaded(ref.id, handle, params, view, state != null))?.let { Engine.freePlugin(it.handle) }
                    sentTracks.fill(null)
                    sync()
                }
            }
        }
        return null
    }

    /** The app of these plugins stopped. Loads them again, unless they had only just started: then they crash. */
    private fun appGone(ids: Set<String>) {
        val dead = instances.filterValues { it.id in ids }
        if (dead.isEmpty()) return
        dead.forEach { (track, plugin) ->
            instances.remove(track)
            if (SystemClock.elapsedRealtime() - plugin.since < 10_000) {
                asked.add(track to plugin.id)
                problem = R.string.aap_failed
            }
        }
        sync()
        dead.values.forEach { Engine.freePlugin(it.handle) }
    }

    /** Takes a .wasm file or bundle in and puts it on a new track. */
    fun addPlugin(uri: Uri) = takePlugin {
        val name = fileName(uri).removeSuffix(".gz").removeSuffix(".tar").substringBeforeLast('.').take(60)
        name to readFile(uri, MAX_PLUGIN_BYTES)
    }

    /** null while the list is on its way. */
    var catalog by mutableStateOf<Result<List<CatalogEntry>>?>(null)
        private set

    /** Instruments of other installed apps, with their makers. */
    var installed by mutableStateOf<List<Pair<PluginRef, String>>>(emptyList())
        private set

    fun loadCatalog() {
        catalog = null
        thread {
            val app = getApplication<Application>()
            val found = runCatching { AapPlugins.instruments(app) }
                .onFailure { Log.w("Olosun", "cannot list installed plugins", it) }.getOrDefault(emptyList())
            app.mainExecutor.execute { installed = found }
            val result = runCatching { parseCatalog(fetch(CATALOG_URL, MAX_CATALOG_BYTES).decodeToString()) }
            result.onFailure { Log.w("Olosun", "cannot read the catalog", it) }
            app.mainExecutor.execute { catalog = result }
        }
    }

    fun addFromCatalog(entry: CatalogEntry) = takePlugin {
        val bytes = fetch(entry.url, entry.size)
        require(entry.matches(bytes)) { "not the file the catalog lists" }
        entry.name to bytes
    }

    /** [source] gives name and file, and runs off the interface thread. */
    private fun takePlugin(source: () -> Pair<String, ByteArray>) {
        val from = project
        loads++
        thread {
            val result = runCatching {
                val (name, bytes) = source()
                PluginRef(name, pluginFiles.add(bytes))
            }
            getApplication<Application>().mainExecutor.execute {
                loads--
                if (project != from || song.tracks.size >= MAX_TRACKS) return@execute
                result.onFailure { Log.w("Olosun", "cannot take plugin", it); problem = R.string.plugin_failed }
                result.onSuccess(::addPluginTrack)
            }
        }
    }

    fun addPluginTrack(ref: PluginRef) {
        // an undone track may have had the same number; the new one starts fresh
        val id = song.addTrack(ref.name, Kind.PLUGIN).tracks.last().id
        val name = project
        loader.execute { store.dropState(name, id) }
        val old = instances.remove(id)
        edit { it.addTrack(ref.name, Kind.PLUGIN).let { s -> s.updateTrack(s.tracks.last().id) { t -> t.copy(plugin = ref) } } }
        old?.let { Engine.freePlugin(it.handle) }
        trackId = song.tracks.last().id
        clipId = 0
    }

    private fun hand(sample: Sample) {
        if (sentSamples.add(sample.id)) Engine.addSample(sample.id, sample.data, sample.channels)
    }

    /** Reads chosen files off the interface thread; [done] gets those that fit, if the project is still open. */
    private fun readSamples(uris: List<Uri>, done: (List<Sample>) -> Unit) {
        val from = project
        var room = MAX_PROJECT_SAMPLES - song.sampleSize()
        thread {
            val fitting = ArrayList<Sample>()
            var failure: Int? = null
            for (uri in uris.take(MAX_ZONES)) {
                runCatching { readSample(fileName(uri), readFile(uri, MAX_SAMPLE_BYTES)) }
                    .onSuccess {
                        if (it.data.size > room) failure = R.string.samples_full
                        else { fitting += it; room -= it.data.size }
                    }
                    .onFailure { Log.w("Olosun", "cannot load sample", it); failure = R.string.sample_failed }
            }
            getApplication<Application>().mainExecutor.execute {
                if (project != from) return@execute
                failure?.let { problem = it }
                done(fitting)
            }
        }
    }

    private fun fileName(uri: Uri): String =
        getApplication<Application>().contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null } ?: "WAV"

    private fun readFile(uri: Uri, limit: Int): ByteArray {
        val bytes = getApplication<Application>().contentResolver.openInputStream(uri)!!.use { it.readNBytes(limit + 1) }
        require(bytes.size <= limit) { "file too large" }
        return bytes
    }

    /** Adds the files as zones of a sampler track; the first import spreads them over the keyboard. */
    fun addZones(track: Int, uris: List<Uri>) = readSamples(uris) { samples ->
        edit { song -> song.updateTrack(track) { it.copy(zones = it.zones.plusSamples(samples)) } }
    }

    fun loadPad(track: Int, pad: Int, uri: Uri) = readSamples(listOf(uri)) { samples ->
        val sample = samples.firstOrNull() ?: return@readSamples
        edit { song ->
            song.updateTrack(track) { t ->
                t.copy(kit = t.kit.mapIndexed { i, p -> if (i == pad) p.copy(sample = sample) else p })
            }
        }
    }

    /** Reads a WAV file chosen by the user and puts it on an oscillator of [track]. */
    fun loadWave(track: Int, oscillator: Int, uri: Uri) {
        val app = getApplication<Application>()
        val from = project
        thread {
            val result = runCatching {
                readWave(fileName(uri), readFile(uri, MAX_WAVE_BYTES))
            }
            app.mainExecutor.execute {
                if (project != from) return@execute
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

    /** Writes the whole song as a 24-bit WAV file to [uri]. */
    fun export(uri: Uri) {
        if (engineError != "" || exporting || loadingPlugin) return
        stop()
        val app = getApplication<Application>()
        val state = history.song
        exporting = true
        Engine.setLoop(0, 0)
        thread {
            val raw = File(app.cacheDir, "export.pcm")
            val result = runCatching {
                val rate = Engine.beginRender()
                check(rate > 0) { "no audio" }
                try {
                    Engine.play(0)
                    val frames = raw.outputStream().buffered().use { renderSong(state, rate, it, Engine::render) }
                    app.contentResolver.openOutputStream(uri, "wt")!!.use { out ->
                        out.write(wavHeader(frames, rate))
                        raw.inputStream().use { it.copyTo(out) }
                    }
                } finally {
                    Engine.endRender()
                }
            }
            raw.delete()
            app.mainExecutor.execute {
                exporting = false
                result.onFailure { Log.e("Olosun", "cannot export", it); problem = R.string.export_failed }
                sync()
            }
        }
    }

    fun preview(pitch: Int) {
        val index = song.tracks.indexOfFirst { it.id == trackId }
        if (engineError == "" && index >= 0) Engine.preview(index, pitch)
    }

    /** A key goes down on the selected track; several holders of one key sound it once. */
    fun press(pitch: Int, velocity: Float) {
        strikes++
        held[pitch]?.let { it.holders++; return }
        val index = song.tracks.indexOfFirst { it.id == trackId }
        if (engineError != "" || exporting || index < 0 || pitch !in 0..127) return
        Engine.live(index, pitch, velocity)
        held[pitch] = Held(index, trackId, if (recording && playing) Engine.position() else null, velocity)
        sounding = held.keys.toSet()
    }

    fun release(pitch: Int) {
        val key = held[pitch] ?: return
        if (--key.holders > 0) return
        held.remove(pitch)
        sounding = held.keys.toSet()
        if (engineError == "") Engine.live(key.engineTrack, pitch, 0f)
        if (playing) take(pitch, key, Engine.position())
        if (held.isEmpty()) flushStep()
    }

    /** A finger moved from the notes [old] to the notes [new]; either may be none. */
    fun finger(old: List<Int>, new: List<Int>, velocity: Float) {
        val entered = new - old.toSet()
        // a new touch is an entry; sliding on only plays
        if (stepEntry && old.isEmpty()) stepNotes += entered
        if (hold) {
            for (pitch in entered) if (latched.remove(pitch)) release(pitch) else { latched += pitch; press(pitch, velocity) }
        } else {
            // a tap too short to stand still enters the path as the finger lifts
            if (new.isEmpty()) enterPath()
            // press first: a note in both sets keeps sounding
            entered.forEach { press(it, velocity) }
            (old - new.toSet()).forEach(::release)
        }
        if (hold) flushStep() // held notes never come up
    }

    /** Called once what is sounding has stood still for a moment. */
    fun enterPath() {
        if (strikes == enteredStrikes || sounding.isEmpty() || song.track(trackId)?.kind == Kind.DRUMS) return
        enteredStrikes = strikes
        path = path.plusSounding(sounding.fold(0) { m, p -> m or maskOf(p % 12) }, tapped, song.keyRoot)
        tapped = null
    }

    fun clearPath() {
        path = emptyList()
    }

    private fun flushStep() {
        if (stepNotes.isEmpty()) return
        val notes = stepNotes.toList()
        stepNotes.clear()
        putStep(Step(notes, stepLength))
    }

    /** Puts a step on the mark and moves the mark on. */
    fun putStep(step: Step) {
        val at = stepMark.coerceIn(0, song.steps.size)
        if (at >= MAX_STEPS) return
        edit { it.copy(steps = it.steps.take(at) + step + it.steps.drop(at + 1)) }
        stepMark = at + 1
    }

    fun removeStep() {
        val at = stepMark.coerceIn(0, song.steps.size)
        val gone = if (at == song.steps.size) at - 1 else at
        if (gone < 0) return
        edit { it.copy(steps = it.steps.filterIndexed { i, _ -> i != gone }) }
        stepMark = gone
    }

    fun clearSteps() {
        edit { it.copy(steps = emptyList()) }
        stepMark = 0
    }

    /** The length of new steps, and of the marked one. */
    fun chooseStepLength(length: Int) {
        stepLength = length
        val at = stepMark
        if (at < song.steps.size) edit { it.copy(steps = it.steps.mapIndexed { i, s -> if (i == at) s.copy(length = length) else s }) }
    }

    fun toggleStepEntry() {
        stepEntry = !stepEntry
        stepNotes.clear()
        stepMark = song.steps.size
    }

    fun stepsToClip() {
        val before = song.track(trackId)?.clips?.map { it.id }.orEmpty()
        edit { it.stepsToClip(trackId, startTick) }
        song.track(trackId)?.clips?.firstOrNull { it.id !in before }?.let { clipId = it.id }
    }

    fun toggleHold() {
        hold = !hold
        releaseAll()
    }

    fun releaseAll() {
        latched.clear()
        for (pitch in held.keys.toList()) {
            held.getValue(pitch).holders = 1
            release(pitch)
        }
    }

    /** What was recorded of a held key up to [now]; it is not recorded again. */
    private fun take(pitch: Int, key: Held, now: Int) {
        var start = key.start ?: return
        key.start = null
        var end = now
        song.loop?.takeIf { it.on }?.let { if (end < start) end = it.end } // released just after the jump back
        // during the count-in only an early hit of the first beat counts
        if (!wrapped && start < startTick) {
            if (start < startTick - SIXTEENTH && end <= startTick) return
            start = startTick
            end = maxOf(end, startTick)
        }
        takes += key.trackId to Take(pitch, start, end, key.velocity)
    }

    /** Puts what was recorded into clips, as one step that can be undone. */
    private fun commit() {
        if (takes.isEmpty()) return
        val recorded = takes.groupBy({ it.first }, { it.second })
        takes.clear()
        edit { song -> recorded.entries.fold(song) { s, (id, notes) -> s.record(id, notes, quantize) } }
        // show where the notes went, if no clip was open
        if (song.clip(trackId, clipId) == null) clipId = song.track(trackId)?.clips?.lastOrNull()?.id ?: 0
    }

    private fun finishRecording(now: Int) {
        held.forEach { (pitch, key) -> take(pitch, key, now) }
        commit()
    }

    fun toggleRecording() {
        if (recording && playing) finishRecording(Engine.position())
        recording = !recording
        if (engineError == "") Engine.setMetronome(recording && playing)
    }

    /** Sets major or minor on the root that fits the notes of the song, weighted by their length. */
    fun detectKey() {
        val histogram = FloatArray(12)
        for (track in song.tracks.filter { it.kind != Kind.DRUMS }) {
            for (note in track.clips.flatMap { it.notes }) histogram[note.pitch % 12] += note.length.toFloat()
        }
        val (root, minor) = io.github.taxuslapis.olosun.detectKey(histogram) ?: return
        edit { it.copy(keyRoot = root, scale = if (minor) MINOR else MAJOR) }
    }

    fun togglePlayPanel() {
        playPanel = !playPanel
        if (!playPanel) releaseAll() // held notes would have no key left to stop them
        prefs.edit().putBoolean("playPanel", playPanel).apply()
    }

    fun cycleQuantize() {
        val grids = listOf(1, SIXTEENTH, PPQ / 2, PPQ)
        quantize = grids[(grids.indexOf(quantize) + 1) % grids.size]
        prefs.edit().putInt("quantize", quantize).apply()
    }

    fun play() {
        if (engineError != "" || exporting) return
        if (playing) finishRecording(Engine.position())
        Engine.setCountIn(recording)
        Engine.setMetronome(recording)
        Engine.play(startTick)
        position = startTick
        lastTick = startTick - BAR
        countingIn = recording
        wrapped = false
        playing = true
    }

    fun stop() {
        val wasPlaying = playing
        playing = false
        countingIn = false
        if (engineError == "") {
            if (wasPlaying) finishRecording(Engine.position())
            Engine.stop()
            Engine.setMetronome(false)
        }
        position = startTick
    }

    /** Saves a scale of the user's own; it replaces one with the same name. */
    fun saveScale(scale: MusicScale) {
        runCatching { scaleStore.save(scale) }
            .onFailure { Log.e("Olosun", "cannot save scale", it); problem = R.string.save_failed }
        ownScales = scaleStore.all()
    }

    fun deleteScale(scale: MusicScale) {
        if (!scaleStore.delete(scale.name)) problem = R.string.delete_failed
        ownScales = scaleStore.all()
    }

    /** Adds scale files as the Tonnetz plugin writes them. */
    fun importScales(uris: List<Uri>) = uris.forEach { uri ->
        runCatching { scaleFromJson(String(readFile(uri, 64 * 1024))) }
            .onSuccess(::saveScale)
            .onFailure { Log.w("Olosun", "cannot load scale", it); problem = R.string.scale_failed }
    }

    /** Called once per frame while playing. */
    fun tick() {
        if (!playing) return // a frame already scheduled when stop() ran
        val now = Engine.position()
        val loop = song.loop?.takeIf { it.on }
        // back at the loop start: what was recorded on this round goes into the song
        if (loop != null && now < lastTick && now >= loop.start) {
            finishRecording(loop.end)
            wrapped = true
        }
        lastTick = now
        // before the first jump back, below the start means the engine is counting in
        countingIn = !wrapped && now < startTick
        position = if (countingIn) startTick else now
        if (loop != null && position < loop.end) return // plays until stopped
        if (!recording && position >= maxOf(song.end(), startTick + BAR)) stop()
    }

    fun setStart(tick: Int) {
        startTick = tick.coerceAtLeast(0) / BAR * BAR
        if (playing) play() else position = startTick
    }

    override fun onCleared() {
        midi.close()
        releaseAll()
        AapPlugins.gone = {}
        keepStates()
        loader.shutdown()
        instances.values.forEach { Engine.freePlugin(it.handle) }
        disk.shutdown()
    }
}
