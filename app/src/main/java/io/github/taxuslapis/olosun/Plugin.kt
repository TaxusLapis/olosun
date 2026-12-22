package io.github.taxuslapis.olosun

import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.zip.GZIPInputStream

/** The plugin of a track: which file or installed plugin ([isAapId]), and the knobs turned away from their presets (by parameter id). */
data class PluginRef(val name: String, val id: String, val params: Map<Long, Double> = emptyMap())

/** A knob of a loaded plugin. */
class PluginParam(val id: Long, val name: String, lowest: Double, highest: Double, default: Double, val stepped: Boolean) : Scale {
    override val min = lowest.toFloat()
    override val max = highest.toFloat()
    override val preset = default.toFloat()
    override val log = false
    override val steps = if (stepped) (max - min).toInt().coerceAtLeast(1) else 100
}

const val MAX_PLUGIN_BYTES = 64 * 1024 * 1024
private const val MAX_BUNDLE_BYTES = 128 * 1024 * 1024 // unpacked; a small archive can hide a huge one

private fun gunzip(bytes: ByteArray): ByteArray {
    val out = ByteArrayOutputStream()
    GZIPInputStream(bytes.inputStream()).use { stream ->
        val buffer = ByteArray(1 shl 16)
        while (true) {
            val n = stream.read(buffer)
            if (n < 0) break
            require(out.size() + n <= MAX_BUNDLE_BYTES) { "the plugin bundle is too large" }
            out.write(buffer, 0, n)
        }
    }
    return out.toByteArray()
}

/** The regular files of a tar archive by name; links and other oddities are left out. */
private fun untar(tar: ByteArray): Map<String, ByteArray> {
    fun text(from: Int, length: Int) = String(tar, from, length).substringBefore('\u0000')
    val files = LinkedHashMap<String, ByteArray>()
    var at = 0
    var longName: String? = null
    while (at + 512 <= tar.size && tar[at] != 0.toByte()) {
        val size = text(at + 124, 12).trim().toLong(8)
        require(size >= 0 && size <= tar.size - at - 512) { "the plugin bundle is damaged" }
        val data = tar.copyOfRange(at + 512, at + 512 + size.toInt())
        when (tar[at + 156].toInt().toChar()) {
            // names too long for the header come in an entry of their own, GNU or POSIX style
            'L' -> longName = String(data).substringBefore('\u0000')
            'x' -> longName = String(data).lineSequence().firstOrNull { " path=" in it }?.substringAfter(" path=")
            '0', '\u0000' -> {
                val prefix = if (text(at + 257, 5) == "ustar") text(at + 345, 155) else ""
                files[longName ?: listOf(prefix, text(at, 100)).filter { it.isNotEmpty() }.joinToString("/")] = data
                longName = null
            }
            else -> longName = null
        }
        at += 512 + (size.toInt() + 511) / 512 * 512
    }
    return files
}

private fun isWasm(bytes: ByteArray) = bytes.size >= 8 && bytes[0] == 0.toByte() && String(bytes, 1, 3) == "asm"

/** A plugin id names a folder, so nothing but the digits of its hash may pass. */
fun isPluginId(id: String) = id.length == 40 && id.all { it in '0'..'9' || it in 'a'..'f' }

/** The plugin files the app has taken in: module.wasm in a folder of its own, with what its bundle brought along. */
class PluginFiles(private val dir: File) {
    fun folder(id: String) = File(dir, id)

    fun has(id: String) = File(folder(id), "module.wasm").isFile

    /** Keeps a copy of a module or a .tar.gz bundle and returns its id; throws if it is neither. */
    fun add(bytes: ByteArray): String {
        val bundle = bytes.size > 2 && bytes[0] == 0x1f.toByte() && bytes[1] == 0x8b.toByte()
        val files = if (bundle) module(untar(gunzip(bytes))) else mapOf("module.wasm" to bytes)
        require(files["module.wasm"]?.let(::isWasm) == true) { "not a WebAssembly module" }
        val id = MessageDigest.getInstance("SHA-1").digest(bytes).joinToString("") { "%02x".format(it) }
        if (!has(id)) {
            // a half-written folder must not pass for the plugin
            val part = File(dir, "$id.part")
            part.deleteRecursively()
            folder(id).deleteRecursively()
            for ((name, data) in files) {
                File(part, name).apply { parentFile!!.mkdirs() }.writeBytes(data)
            }
            check(part.renameTo(folder(id))) { "cannot keep the plugin" }
        }
        return id
    }

    /** The files next to the module.wasm nearest the top, named relative to it. */
    private fun module(all: Map<String, ByteArray>): Map<String, ByteArray> {
        val clean = all.mapKeys { it.key.removePrefix("./") }
        val main = clean.keys.filter { it == "module.wasm" || it.endsWith("/module.wasm") }
            .minByOrNull { name -> name.count { it == '/' } } ?: return emptyMap()
        val base = main.removeSuffix("module.wasm")
        val files = clean.filterKeys { it.startsWith(base) }.mapKeys { it.key.removePrefix(base) }
        // no name may lead out of the folder
        require(files.keys.none { name -> '\\' in name || name.split('/').any { it == "" || it == "." || it == ".." } }) {
            "the plugin bundle has an unsafe file name"
        }
        return files
    }
}
