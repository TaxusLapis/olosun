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
    .put("tracks", JSONArray(tracks.map { t ->
        JSONObject()
            .put("id", t.id).put("name", t.name).put("kind", t.kind.name)
            .put("volume", t.volume.toDouble()).put("pan", t.pan.toDouble()).put("mute", t.mute).put("solo", t.solo)
            .put("clips", JSONArray(t.clips.map { c ->
                JSONObject().put("id", c.id).put("start", c.start).put("length", c.length)
                    .put("notes", JSONArray(c.notes.map { n ->
                        JSONArray(listOf(n.start, n.length, n.pitch, n.velocity.toDouble()))
                    }))
            }))
    }))

private fun JSONObject.float(key: String) = getDouble(key).toFloat()

/** Throws on a damaged file; numbers are forced into range because the engine trusts them. */
fun songFromJson(json: JSONObject) = Song(
    tempo = json.getInt("tempo").coerceIn(20, 300),
    keyRoot = json.getInt("keyRoot").coerceIn(0, 11),
    minor = json.getBoolean("minor"),
    master = json.float("master").coerceIn(0f, 1f),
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
        )
    }.take(MAX_TRACKS),
)

/** One JSON file per project in [folder]. */
class ProjectStore(private val folder: File) {
    private fun file(name: String) =
        File(folder, requireNotNull(cleanName(name)) { "not a project name: $name" } + ".json")

    fun names(): List<String> = folder.listFiles { f -> f.extension == "json" }
        ?.sortedByDescending { it.lastModified() }?.map { it.nameWithoutExtension }.orEmpty()

    fun load(name: String): Song = songFromJson(JSONObject(file(name).readText()))
    fun delete(name: String): Boolean = file(name).delete()

    /** Written beside the old file first, so a crash never leaves half a project. */
    fun save(name: String, song: Song) {
        if (!folder.isDirectory && !folder.mkdirs()) throw IOException("cannot create $folder")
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
