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
    .put("version", 1).put("tempo", tempo).put("keyRoot", keyRoot).put("minor", minor).put("master", master.toDouble())
    .put("loop", loop?.let { JSONObject().put("start", it.start).put("end", it.end).put("on", it.on) })
    .put("tracks", JSONArray(tracks.map { t ->
        JSONObject()
            .put("id", t.id).put("name", t.name).put("kind", t.kind.name)
            .put("volume", t.volume.toDouble()).put("pan", t.pan.toDouble()).put("mute", t.mute).put("solo", t.solo)
            .put("sound", t.sound.toJson())
            .put("clips", JSONArray(t.clips.map { c ->
                JSONObject().put("id", c.id).put("start", c.start).put("length", c.length)
                    .put("notes", JSONArray(c.notes.map { n ->
                        JSONArray(listOf(n.start, n.length, n.pitch, n.velocity.toDouble()))
                    }))
            }))
    }))

private fun Sound.toJson(): JSONObject {
    val json = JSONObject().put("params", JSONArray(params.map { it.toDouble() }))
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
) = Song(
    tempo = json.getInt("tempo").coerceIn(20, 300),
    keyRoot = json.getInt("keyRoot").coerceIn(0, 11),
    minor = json.getBoolean("minor"),
    master = json.float("master").coerceIn(0f, 1f),
    loop = json.optJSONObject("loop")?.let { Loop(it.getInt("start"), it.getInt("end"), it.getBoolean("on")) }
        ?.takeIf { it.start >= 0 && it.end > it.start },
    tracks = json.getJSONArray("tracks").objects { t ->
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
        )
    }.take(MAX_TRACKS),
)

/** One JSON file per project in [folder]. */
class ProjectStore(private val folder: File) {
    private fun file(name: String) =
        File(folder, requireNotNull(cleanName(name)) { "not a project name: $name" } + ".json")

    fun names(): List<String> = folder.listFiles { f -> f.extension == "json" }
        ?.sortedByDescending { it.lastModified() }?.map { it.nameWithoutExtension }.orEmpty()

    fun load(name: String): Song = songFromJson(JSONObject(file(name).readText())) { id, waveName ->
        require(id.length == 40 && id.all { it in "0123456789abcdef" }) { "bad waveform id" }
        Wave(waveName, waveFile(id).readBytes().toFloats())
    }

    // shortcut: waves of deleted or changed sounds stay on disk; clean up if the folder ever grows large
    private fun waveFile(id: String) = File(folder, "waves/$id.f32")
    fun delete(name: String): Boolean = file(name).delete()

    /** Written beside the old file first, so a crash never leaves half a project. */
    fun save(name: String, song: Song) {
        if (!folder.isDirectory && !folder.mkdirs()) throw IOException("cannot create $folder")
        for (wave in song.tracks.flatMap { listOfNotNull(it.sound.wave1, it.sound.wave2) }) {
            val stored = waveFile(wave.id)
            if (stored.exists()) continue
            stored.parentFile?.mkdirs()
            val part = File(stored.path + ".tmp")
            part.writeBytes(wave.samples.toBytes())
            Files.move(part.toPath(), stored.toPath(), StandardCopyOption.ATOMIC_MOVE)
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
