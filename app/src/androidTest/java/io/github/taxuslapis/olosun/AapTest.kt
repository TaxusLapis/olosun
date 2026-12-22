package io.github.taxuslapis.olosun

import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.androidaudioplugin.hosting.AudioPluginSurfaceControlClient
import kotlin.math.sqrt

/** Needs an AAP instrument (OS-251) on the device. Run with scripts/aap-test.sh: Gradle's own task deletes the songs. */
class AapTest {
    private fun level(samples: FloatArray) = sqrt(samples.sumOf { (it * it).toDouble() } / samples.size)

    private fun stopItsApp() = InstrumentationRegistry.getInstrumentation().uiAutomation
        .executeShellCommand("am force-stop org.androidaudioplugin.ports.juce.os251").use { fd ->
            android.os.ParcelFileDescriptor.AutoCloseInputStream(fd).readBytes() // until it is done
        }

    @Test fun playsAnInstalledInstrument() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val gone = ArrayBlockingQueue<Set<String>>(1)
        AapPlugins.gone = { gone.offer(it) }
        val found = AapPlugins.instruments(context)
        Log.i("AapTest", "found: $found")
        assumeTrue(found.isNotEmpty())
        stopItsApp() // freshly started it counts its instances from 0, before and after it dies below
        assertNull(Engine.start())
        val handle = AapPlugins.load(context, found.first().first.id)
        assertTrue(handle != 0L)
        assertEquals("", Engine.pluginError(handle))
        assertEquals("", Engine.pageUri(handle))
        val view = AapPlugins.view(context, found.first().first.id, handle)!!
        assertTrue("the instance has a number", view.instance >= 0)
        val size = runBlocking {
            AudioPluginSurfaceControlClient(context).getPreferredSizeNoHandler(view.app, view.plugin, view.instance)
        }
        Log.i("AapTest", "view ${size.toList()}")
        assertTrue("its view has a size", size.all { it > 0 })
        val names = Engine.pluginNames(handle)
        val ranges = Engine.pluginRanges(handle)
        names.forEachIndexed { i, n -> Log.i("AapTest", "$n ${ranges.slice(5 * i until 5 * i + 5)}") }
        assertTrue(names.isNotEmpty())

        val rate = Engine.beginRender()
        Engine.setPlugin(0, handle)
        Engine.setGain(0, 1f, 1f)
        val block = FloatArray(2 * 96)
        fun second(): FloatArray {
            val out = FloatArray(rate / 96 * block.size)
            val times = LongArray(rate / 96) { b ->
                val from = System.nanoTime()
                Engine.render(block)
                (System.nanoTime() - from).also { block.copyInto(out, b * block.size) }
            }.sorted()
            Log.i("AapTest", "level ${level(out)}, block median ${times[times.size / 2] / 1000} us, " +
                "99% ${times[times.size * 99 / 100] / 1000} us, worst ${times.last() / 1000} us of ${96_000_000 / rate}")
            return out
        }
        assertTrue("silent before a note", level(second()) < 0.001)
        Engine.live(0, 60, 1f)
        val loud = level(second())
        assertTrue("a note sounds", loud > 0.01)
        val volume = names.indexOfFirst { "vol" in it.lowercase() }
        assumeTrue(volume >= 0)
        Engine.setPluginParam(handle, volume, ranges[5 * volume + 1])
        second()
        assertTrue("volume at its lowest is quieter", level(second()) < loud / 4)
        Engine.setPluginParam(handle, volume, ranges[5 * volume + 3])
        Engine.setPluginParam(handle, 13, 0.123)
        second()
        assertTrue("and back", level(second()) > loud / 4)
        assertEquals("what the host sets is no turn by the plugin", emptyList<Double>(), Engine.pluginChanged(handle).toList())

        // the plugin's app dies: silence, no crash, and it can be loaded again
        stopItsApp()
        assertTrue("the app is told", found.first().first.id in gone.poll(5, TimeUnit.SECONDS).orEmpty())
        second()
        assertTrue("silent once its app is gone", level(second()) < 0.001)
        val again = AapPlugins.load(context, found.first().first.id)
        assertEquals("", Engine.pluginError(again))
        Engine.setPlugin(0, again)
        Engine.render(block)
        Engine.freePlugin(handle)
        Engine.live(0, 64, 1f)
        assertTrue("sounds again", level(second()) > 0.01)
        Engine.setPlugin(0, 0)
        Engine.render(block)
        Engine.endRender()
        Engine.freePlugin(again)
    }
}
