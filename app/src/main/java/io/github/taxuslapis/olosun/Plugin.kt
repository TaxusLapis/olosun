package io.github.taxuslapis.olosun

import java.io.File
import java.security.MessageDigest

/** The WebCLAP plugin of a track: which file, and the knobs turned away from their presets (by parameter id). */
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

/** A plugin id names a folder, so nothing but the digits of its hash may pass. */
fun isPluginId(id: String) = id.length == 40 && id.all { it in '0'..'9' || it in 'a'..'f' }

/** The plugin files the app has taken in, each as module.wasm in a folder of its own, which is all it may read. */
class PluginFiles(private val dir: File) {
    fun folder(id: String) = File(dir, id)

    fun has(id: String) = File(folder(id), "module.wasm").isFile

    /** Keeps a copy and returns its id; throws if this is no WebAssembly module. */
    fun add(bytes: ByteArray): String {
        require(bytes.size >= 8 && bytes[0] == 0.toByte() && String(bytes, 1, 3) == "asm") { "not a WebAssembly module" }
        val id = MessageDigest.getInstance("SHA-1").digest(bytes).joinToString("") { "%02x".format(it) }
        if (!has(id)) {
            folder(id).mkdirs()
            // a half-written file must not pass for the plugin
            val part = File(folder(id), "part")
            part.writeBytes(bytes)
            check(part.renameTo(File(folder(id), "module.wasm"))) { "cannot keep the plugin" }
        }
        return id
    }
}
