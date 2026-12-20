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
    external fun setTempo(bpm: Int)
    /** No loop unless [end] is after [start]. */
    external fun setLoop(start: Int, end: Int)
    external fun play(fromTick: Int)
    external fun stop()
    external fun preview(track: Int, key: Int)
    external fun position(): Int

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
