package io.github.taxuslapis.olosun

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Undo and redo over immutable songs. */
class History(initial: Song) {
    var song = initial
        private set
    private val past = ArrayDeque<Song>()
    private val future = ArrayDeque<Song>()
    val canUndo get() = past.isNotEmpty()
    val canRedo get() = future.isNotEmpty()

    fun edit(change: (Song) -> Song) {
        val next = change(song)
        if (next == song) return
        past.addLast(song)
        if (past.size > 200) past.removeFirst()
        future.clear()
        song = next
    }

    fun undo() {
        val previous = past.removeLastOrNull() ?: return
        future.addLast(song)
        song = previous
    }

    fun redo() {
        val next = future.removeLastOrNull() ?: return
        past.addLast(song)
        song = next
    }
}

private fun <T> JSONArray.objects(read: (JSONObject) -> T) = List(length()) { read(getJSONObject(it)) }

fun Song.toJson(): JSONObject = JSONObject()
    .put("version", 1).put("tempo", tempo).put("keyRoot", keyRoot).put("steps", JSONArray(steps.map { JSONObject().put("notes", JSONArray(it.notes)).put("length", it.length) }))
    .put("scale", scale.name).put("scaleMask", scale.mask).put("master", master.toDouble())
    .put("limiter", limiter.toDouble())
    .put("loop", loop?.let { JSONObject().put("start", it.start).put("end", it.end).put("on", it.on) })
    .put("tracks", JSONArray(tracks.map { t ->
        JSONObject()
            .put("id", t.id).put("name", t.name).put("kind", t.kind.name)
            .put("volume", t.volume.toDouble()).put("pan", t.pan.toDouble()).put("mute", t.mute).put("solo", t.solo)
            .put("sound", t.sound.toJson())
            .put("fx", t.fx.toJson())
            .put("plugin", t.plugin?.let { p ->
                JSONObject().put("name", p.name).put("id", p.id)
                    .put("params", JSONObject(p.params.entries.associate { it.key.toString() to it.value }))
            })
            .put("kit", JSONArray(t.kit.map { p ->
                JSONObject().put("params", p.params.toJson()).put("sample", p.sample?.toJson())
            }))
            .put("zones", JSONArray(t.zones.map { z ->
                JSONObject().put("params", z.params.toJson()).put("sample", z.sample.toJson())
            }))
            .put("clips", JSONArray(t.clips.map { c ->
                JSONObject().put("id", c.id).put("start", c.start).put("length", c.length)
                    .put("notes", JSONArray(c.notes.map { n ->
                        JSONArray(listOf(n.start, n.length, n.pitch, n.velocity.toDouble()))
                    }))
            }))
    }))

private fun List<Float>.toJson() = JSONArray(map { it.toDouble() })

private fun Sample.toJson() = JSONObject().put("name", name).put("id", id).put("channels", channels)

/** Stored values in the order of [scales]; missing or broken ones get their preset. */
private fun values(json: JSONArray?, scales: List<Scale>) = scales.mapIndexed { i, scale ->
    val v = json?.optDouble(i, Double.NaN)?.toFloat() ?: Float.NaN
    if (v.isFinite()) v.coerceIn(scale.min, scale.max) else scale.preset
}

private fun Sound.toJson(): JSONObject {
    val json = JSONObject().put("params", params.toJson())
    listOf("wave1" to wave1, "wave2" to wave2).forEach { (key, wave) ->
        if (wave != null) json.put(key, JSONObject().put("name", wave.name).put("id", wave.id))
    }
    return json
}

/** Projects from before the synth have no sound; knobs added later get their preset. */
private fun soundFromJson(json: JSONObject?, waves: (String, String) -> Wave): Sound {
    if (json == null) return Sound()
    val values = json.getJSONArray("params")
    var sound = Sound()
    for (p in SynthParam.entries) {
        val v = if (p.ordinal < values.length()) values.getDouble(p.ordinal).toFloat() else p.preset
        sound = sound.with(p, if (v.isFinite()) v else p.preset)
    }
    fun wave(key: String) = json.optJSONObject(key)?.let { waves(it.getString("id"), it.getString("name")) }
    return sound.copy(wave1 = wave("wave1"), wave2 = wave("wave2"))
}

private fun JSONObject.float(key: String) = getDouble(key).toFloat()

/** Throws on a damaged file; numbers are forced into range because the engine trusts them. */
fun songFromJson(
    json: JSONObject,
    waves: (id: String, name: String) -> Wave = { id, _ -> throw IOException("missing waveform $id") },
    samples: (id: String, name: String, channels: Int) -> Sample = { id, _, _ -> throw IOException("missing sample $id") },
) = Song(
    tempo = json.getInt("tempo").coerceIn(20, 300),
    keyRoot = json.getInt("keyRoot").coerceIn(0, 11),
    // projects from before the scales only knew major and minor
    scale = json.optString("scale").takeIf { it.isNotEmpty() }
        ?.let { MusicScale(it, json.getInt("scaleMask") and 0xfff or 1) }
        ?: if (json.optBoolean("minor")) MINOR else MAJOR,
    master = json.float("master").coerceIn(0f, 1f),
    steps = json.optJSONArray("steps")?.objects { step ->
        val notes = step.getJSONArray("notes")
        Step(
            (0 until minOf(notes.length(), 16)).map { notes.getInt(it) }.filter { it in 0..127 },
            step.getInt("length").coerceIn(SIXTEENTH, 2 * BAR),
        )
    }.orEmpty().take(MAX_STEPS),
    loop = json.optJSONObject("loop")?.let { Loop(it.getInt("start"), it.getInt("end"), it.getBoolean("on")) }
        ?.takeIf { it.start >= 0 && it.end > it.start },
    limiter = json.optDouble("limiter", FxParam.CEILING.toDouble()).toFloat().let {
        if (it.isFinite()) it.coerceIn(-24f, 0f) else FxParam.CEILING
    },
    tracks = json.getJSONArray("tracks").objects { t ->
        fun sample(holder: JSONObject) = holder.optJSONObject("sample")?.let {
            samples(it.getString("id"), it.getString("name"), it.getInt("channels").coerceIn(1, 2))
        }
        Track(
            t.getInt("id"), t.getString("name"), Kind.valueOf(t.getString("kind")),
            t.float("volume").coerceIn(0f, 1f), t.float("pan").coerceIn(-1f, 1f),
            t.getBoolean("mute"), t.getBoolean("solo"),
            t.getJSONArray("clips").objects { c ->
                val notes = c.getJSONArray("notes")
                Clip(
                    c.getInt("id"), c.getInt("start").coerceAtLeast(0), c.getInt("length").coerceAtLeast(BAR),
                    List(notes.length()) { i ->
                        val n = notes.getJSONArray(i)
                        Note(
                            n.getInt(0).coerceAtLeast(0), n.getInt(1).coerceAtLeast(1), n.getInt(2).coerceIn(0, 127),
                            n.getDouble(3).toFloat().coerceIn(0.05f, 1f),
                        )
                    },
                )
            },
            soundFromJson(t.optJSONObject("sound"), waves),
            // projects from before have no kit, zones or effects
            List(PADS) { i ->
                val p = t.optJSONArray("kit")?.optJSONObject(i)
                Pad(values(p?.optJSONArray("params"), PadParam.entries), p?.let(::sample))
            },
            t.optJSONArray("zones")?.objects { z ->
                Zone(requireNotNull(sample(z)) { "zone without sample" }, values(z.getJSONArray("params"), ZoneParam.entries))
            }.orEmpty().take(MAX_ZONES),
            values(t.optJSONArray("fx"), FxParam.entries),
            plugin = t.optJSONObject("plugin")?.let(::pluginFromJson),
        )
    }.take(MAX_TRACKS),
)

/** One JSON file per project in [folder]. */
class ProjectStore(private val folder: File) {
    private fun file(name: String) =
        File(folder, requireNotNull(cleanName(name)) { "not a project name: $name" } + ".json")

    fun names(): List<String> = folder.listFiles { f -> f.extension == "json" }
        ?.sortedByDescending { it.lastModified() }?.map { it.nameWithoutExtension }.orEmpty()

    fun load(name: String): Song {
        val loaded = HashMap<String, Sample>() // pads and zones often share a recording
        fun bytes(id: String): FloatArray {
            require(id.length == 40 && id.all { it in "0123456789abcdef" }) { "bad waveform id" }
            return waveFile(id).readBytes().toFloats()
        }
        return songFromJson(
            JSONObject(file(name).readText()),
            { id, waveName -> Wave(waveName, bytes(id)) },
            { id, sampleName, channels ->
                loaded.getOrPut("$id/$channels/$sampleName") { Sample(sampleName, bytes(id), channels) }
            },
        )
    }

    private fun keep(id: String, data: () -> FloatArray) {
        val stored = waveFile(id)
        if (stored.exists()) return
        stored.parentFile?.mkdirs()
        val part = File(stored.path + ".tmp")
        part.writeBytes(data().toBytes())
        Files.move(part.toPath(), stored.toPath(), StandardCopyOption.ATOMIC_MOVE)
    }

    // shortcut: waves of deleted or changed sounds stay on disk; clean up if the folder ever grows large
    private fun waveFile(id: String) = File(folder, "waves/$id.f32")
    fun delete(name: String): Boolean = file(name).delete().also { if (it) states(name).deleteRecursively() }

    private fun states(name: String) = File(folder, "states/${file(name).nameWithoutExtension}")

    /** What the plugin on a track remembers beyond its knobs. It is not part of the song, so undo leaves it alone. */
    fun saveState(name: String, track: Int, plugin: String, state: ByteArray) {
        val dir = states(name)
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException("cannot create $dir")
        val temp = File(dir, "$track.tmp")
        temp.writeBytes("$plugin\n".toByteArray() + state)
        Files.move(temp.toPath(), File(dir, "$track").toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    /** null if there is none, or only one of another plugin that was on the track before. */
    fun loadState(name: String, track: Int, plugin: String): ByteArray? {
        val stored = File(states(name), "$track").takeIf { it.isFile }?.readBytes() ?: return null
        val head = "$plugin\n".toByteArray()
        return stored.takeIf { it.size > head.size && it.copyOf(head.size).contentEquals(head) }?.copyOfRange(head.size, stored.size)
    }

    fun dropState(name: String, track: Int) { File(states(name), "$track").delete() }

    /** Written beside the old file first, so a crash never leaves half a project. */
    fun save(name: String, song: Song) {
        if (!folder.isDirectory && !folder.mkdirs()) throw IOException("cannot create $folder")
        for (track in song.tracks) {
            listOfNotNull(track.sound.wave1, track.sound.wave2).forEach { keep(it.id) { it.samples } }
            (track.kit.mapNotNull { it.sample } + track.zones.map { it.sample }).forEach { keep(it.id) { it.data } }
        }
        val target = file(name)
        val temp = File(folder, target.name + ".tmp")
        temp.writeText(song.toJson().toString())
        Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    companion object {
        /** Letters, digits, spaces, '-' and '_' only; null if nothing is left. */
        fun cleanName(name: String): String? = name.filter { it.isLetterOrDigit() || it in " -_" }
            .trim().take(60).ifEmpty { null }
    }
}

/** A scale file of the Tonnetz plugin: a name and the degrees above the root. */
fun scaleFromJson(text: String): MusicScale {
    val json = JSONObject(text)
    val degrees = json.getJSONArray("notes")
    val mask = (0 until degrees.length()).fold(1) { m, i ->
        val d = degrees.getInt(i)
        require(d in 0..11) { "degree out of range" }
        m or (1 shl d)
    }
    return MusicScale(json.getString("name").trim().take(60).also { require(it.isNotEmpty()) }, mask)
}

fun MusicScale.toJson(): String =
    JSONObject().put("name", name).put("notes", JSONArray((0..11).filter { mask.has(it) })).toString()

/** The user's own scales, one file each. */
class ScaleStore(private val dir: File) {
    private fun file(name: String) = File(dir, (ProjectStore.cleanName(name) ?: "scale") + ".json")

    fun all(): List<MusicScale> = dir.listFiles { f -> f.extension == "json" }.orEmpty()
        .mapNotNull { runCatching { scaleFromJson(it.readText()) }.getOrNull() }
        .sortedBy { it.name.lowercase() }

    fun save(scale: MusicScale) {
        dir.mkdirs()
        file(scale.name).writeText(scale.toJson())
    }

    fun delete(name: String) = file(name).delete()
}

private fun pluginFromJson(json: JSONObject): PluginRef? {
    val id = json.getString("id")
    if (!isPluginId(id) && !isAapId(id)) return null
    val params = json.getJSONObject("params")
    return PluginRef(
        json.getString("name").take(60), id,
        params.keys().asSequence().take(512).mapNotNull { key ->
            val value = params.getDouble(key)
            key.toLongOrNull()?.takeIf { value.isFinite() }?.let { it to value }
        }.toMap(),
    )
}
