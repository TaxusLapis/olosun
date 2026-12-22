package io.github.taxuslapis.olosun

import android.content.Context
import kotlinx.coroutines.runBlocking
import org.androidaudioplugin.PluginInformation
import org.androidaudioplugin.hosting.AudioPluginClientBase
import org.androidaudioplugin.hosting.AudioPluginHostHelper

private const val AAP_PREFIX = "aap:"

/** A [PluginRef.id] that names an installed plugin instead of a file. */
fun isAapId(id: String) = id.startsWith(AAP_PREFIX) && id.length in AAP_PREFIX.length + 1..1024

/** Where an installed plugin's own view comes from. */
class AapView(val app: String, val plugin: String, val instance: Int)

/** Instruments that other installed apps offer (AAP, Audio Plugins For Android). */
object AapPlugins {
    private class Client(context: Context) : AudioPluginClientBase(context) {
        val handle get() = native.native
    }
    private var client: Client? = null // lives as long as the process, like the engine that plays its plugins

    /** Gets the ids of the plugins that stopped because their app did. Any thread. */
    @Volatile var gone: (Set<String>) -> Unit = {}

    private fun installed(context: Context): List<PluginInformation> = AudioPluginHostHelper.queryAudioPluginServices(context)
        .flatMap { it.plugins }.filter { it.isInstrument && isAapId(AAP_PREFIX + it.pluginId.orEmpty()) }

    /** Name and maker of each instrument, as a track would refer to it. Off the interface thread. */
    fun instruments(context: Context): List<Pair<PluginRef, String>> = installed(context)
        .map { PluginRef(it.displayName.take(60), AAP_PREFIX + it.pluginId) to it.developer.orEmpty().take(60) }
        .sortedBy { it.first.name.lowercase() }

    /** The view of a loaded plugin, null if it brings none. */
    fun view(context: Context, id: String, handle: Long): AapView? = installed(context)
        .firstOrNull { AAP_PREFIX + it.pluginId == id && it.uiViewFactory != null }
        ?.let { AapView(it.packageName, it.pluginId!!, Engine.aapInstance(handle)) }

    /** Starts the plugin's app if need be; slow. A handle as from [Engine.loadPlugin]. */
    @Synchronized fun load(context: Context, id: String, state: ByteArray? = null): Long {
        val plugin = installed(context).first { AAP_PREFIX + it.pluginId == id }
        val client = client ?: Client(context).also {
            client = it
            it.onDisconnectingListeners += { app -> gone(app.serviceInfo.plugins.map { p -> AAP_PREFIX + p.pluginId }.toSet()) }
        }
        runBlocking { client.connectToPluginService(plugin.packageName) }
        return Engine.loadAap(client.handle, plugin.pluginId!!, state)
    }
}
