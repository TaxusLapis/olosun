package io.github.taxuslapis.olosun

/** The native audio engine (app/src/main/cpp). Calls before [start] succeeded do nothing. */
object Engine {
    init { System.loadLibrary("olosun") }

    /** Returns null on success, otherwise the reason. */
    @Synchronized external fun start(): String?

    /** Track i owns the events [ends[i-1], ends[i]). */
    external fun setNotes(ticks: IntArray, keys: IntArray, velocities: FloatArray, ends: IntArray)
    external fun setGain(track: Int, left: Float, right: Float)
    external fun setParams(track: Int, values: FloatArray)
    /** [samples] holds whole frames of [WAVE_SIZE]; null removes the wave. */
    external fun setWave(track: Int, oscillator: Int, samples: FloatArray?)
    /** The track plays the drum sampler instead of the synth. */
    external fun setDrums(track: Int, drums: Boolean)
    external fun setPads(track: Int, values: FloatArray)
    external fun setFx(track: Int, values: FloatArray)
    external fun setCeiling(decibels: Float)

    /** Slow; call off the interface thread. Returns a handle, or 0 without audio; [pluginError] says if it worked.
     * [state] is an earlier [pluginState]; the knobs then stand where they stood in it. */
    external fun loadPlugin(path: String, cacheDir: String, state: ByteArray? = null): Long
    /** The same for an installed plugin; [client] is a native client connected to its app. */
    external fun loadAap(client: Long, id: String, state: ByteArray? = null): Long
    /** All the plugin remembers, null if it gives none. Slow; off the interface thread. */
    external fun pluginState(handle: Long): ByteArray?
    /** The number the plugin's app knows it by, -1 for a plugin from a file. */
    external fun aapInstance(handle: Long): Int
    external fun pluginError(handle: Long): String
    external fun pluginNames(handle: Long): Array<String>
    /** Five numbers per parameter: id, lowest, highest, preset, 1 if it goes in steps. */
    external fun pluginRanges(handle: Long): DoubleArray
    external fun setPluginParam(handle: Long, index: Int, value: Double)
    /** A second handle to the same plugin; free it with [freePlugin]. */
    external fun sharePlugin(handle: Long): Long
    /** Where the plugin's own page starts; empty if it has none. */
    external fun pageUri(handle: Long): String
    external fun pageResource(handle: Long, path: String, type: Array<String?>): ByteArray?
    external fun pageReceive(handle: Long, message: ByteArray)
    external fun pagePoll(handle: Long): Array<ByteArray>
    external fun pageClose(handle: Long)
    /** Index and value for each parameter the plugin changed itself. */
    external fun pluginChanged(handle: Long): DoubleArray
    /** 0: the track has no plugin. */
    external fun setPlugin(track: Int, handle: Long)
    external fun freePlugin(handle: Long)
    /** Hands a recording over once; pads and zones then name it by [id]. */
    external fun addSample(id: String, data: FloatArray, channels: Int)
    external fun clearSamples()
    external fun setPadSample(track: Int, pad: Int, id: String)
    /** null [ids]: the track is not a sampler. */
    external fun setZones(track: Int, ids: Array<String>?, params: FloatArray)
    external fun setTempo(bpm: Int)
    /** No loop unless [end] is after [start]. */
    external fun setLoop(start: Int, end: Int)
    external fun play(fromTick: Int)
    external fun stop()
    external fun preview(track: Int, key: Int)
    /** Negative during the count-in. */
    external fun position(): Int
    /** A note played by hand: [velocity] 0 ends it. */
    external fun live(track: Int, key: Int, velocity: Float)
    /** The next [play] first counts in one bar. */
    external fun setCountIn(on: Boolean)
    external fun setMetronome(on: Boolean)

    /** Silences the device and resets the engine for [render]; returns the sample rate, 0 if there is no audio. */
    external fun beginRender(): Int
    /** The next interleaved stereo frames; only between [beginRender] and [endRender]. */
    external fun render(out: FloatArray)
    external fun endRender()

    /** Pauses the audio stream while the app is in the background. */
    external fun setActive(active: Boolean)

    fun setTracks(tracks: List<List<Event>>) {
        val all = tracks.flatten()
        var end = 0
        setNotes(
            IntArray(all.size) { all[it].tick },
            IntArray(all.size) { all[it].pitch },
            FloatArray(all.size) { all[it].velocity },
            IntArray(tracks.size) { end += tracks[it].size; end },
        )
    }
}
