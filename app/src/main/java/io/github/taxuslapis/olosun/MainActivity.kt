package io.github.taxuslapis.olosun

import android.app.Activity
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.FrameLayout
import java.io.File
import kotlin.concurrent.thread

object Engine {
    init { System.loadLibrary("olosun") }

    /** Returns null on success, otherwise the reason. */
    @Synchronized external fun start(pluginPath: String, cacheDir: String): String?
    external fun setNote(on: Boolean)
}

// Step 1 test screen; replaced by the real interface in step 2.
class MainActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        var playing = false
        val button = Button(this).apply {
            setText(R.string.loading)
            textSize = 24f
            isEnabled = false
            setOnClickListener {
                playing = !playing
                Engine.setNote(playing)
                setText(if (playing) R.string.stop else R.string.play)
            }
        }
        setContentView(FrameLayout(this).apply {
            addView(button, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        })

        thread {
            val plugin = File(filesDir, "clack_plugin_polysynth.wasm")
            assets.open(plugin.name).use { input -> plugin.outputStream().use { input.copyTo(it) } }
            val error = Engine.start(plugin.path, cacheDir.path)
            android.util.Log.i("Olosun", error ?: "synth ready")
            runOnUiThread {
                if (error == null) {
                    Engine.setNote(false)
                    button.setText(R.string.play)
                    button.isEnabled = true
                } else {
                    button.text = getString(R.string.failed, error)
                }
            }
        }
    }

    override fun onStop() {
        super.onStop()
        Engine.setNote(false)
    }
}
