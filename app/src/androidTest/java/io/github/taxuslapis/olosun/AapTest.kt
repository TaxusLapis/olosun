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

    private val itsApp = "org.androidaudioplugin.ports.juce.os251"

    private fun shell(command: String) = InstrumentationRegistry.getInstrumentation().uiAutomation
        .executeShellCommand(command).use { fd ->
            String(android.os.ParcelFileDescriptor.AutoCloseInputStream(fd).readBytes()).trim() // until it is done
        }
    private fun stopItsApp() = shell("am force-stop $itsApp")

    /** STOP makes it hang, CONT lets it go on. */
    private fun signal(name: String) = shell("run-as $itsApp kill -$name ${shell("pidof $itsApp")}")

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

        // what it remembers goes into a new instance, also while nothing plays
        fun state(of: Long): ByteArray {
            val from = System.nanoTime()
            val state = Engine.pluginState(of)
            Log.i("AapTest", "state of ${state?.size} bytes in ${(System.nanoTime() - from) / 1_000_000} ms")
            return state!!
        }
        state(handle)
        Engine.setPluginParam(handle, volume, ranges[5 * volume + 1])
        second()
        val quiet = state(handle)
        assertEquals("twice without a block between", quiet.toList(), state(handle).toList())
        val copy = AapPlugins.load(context, found.first().first.id, quiet)
        assertEquals("", Engine.pluginError(copy))
        assertEquals("a restored value is no turn", emptyList<Double>(), Engine.pluginChanged(copy).toList())
        Engine.setPlugin(1, copy)
        Engine.setGain(1, 1f, 1f)
        Engine.render(block)
        Engine.live(1, 60, 1f)
        assertTrue("its volume came along", level(second()) < loud / 4)
        Engine.setPluginParam(copy, volume, ranges[5 * volume + 3])
        second()
        assertTrue("and can be turned", level(second()) > loud / 4)
        Engine.setPlugin(1, 0)
        Engine.render(block)
        Engine.freePlugin(copy)
        Engine.setPluginParam(handle, volume, ranges[5 * volume + 3])
        second()

        // the plugin's app hangs: only its track goes silent, and a key let go meanwhile does not sound on afterwards
        signal("STOP")
        Engine.render(block) // a file being rendered waits for it once
        val from = System.nanoTime()
        assertTrue("silent while its app hangs", level(second()) < 0.001)
        assertTrue("and nothing waits for it", System.nanoTime() - from < 500_000_000)
        Engine.live(0, 60, 0f)
        Engine.render(block)
        signal("CONT")
        Thread.sleep(200)
        repeat(3) { second() }
        assertTrue("the key is up", level(second()) < 0.001)
        Engine.live(0, 60, 1f)
        assertTrue("it plays on", level(second()) > 0.01)
        Engine.live(0, 60, 0f)

        // the same with the sound card running
        Engine.setGain(0, 0f, 0f)
        Engine.endRender()
        fun ticks(): Int = Engine.position().let { Thread.sleep(2000); Engine.position() - it }
        Engine.play(0)
        Thread.sleep(300)
        val usual = ticks()
        signal("STOP")
        val hung = ticks()
        Log.i("AapTest", "ticks in 2 s: $usual, with its app hanging $hung")
        assertTrue("the song runs", usual > 0)
        assertEquals("and goes on", usual.toDouble(), hung.toDouble(), usual * 0.05)
        Engine.setPlugin(0, 0)
        Thread.sleep(100)
        Engine.setPlugin(0, handle)
        signal("CONT")
        Engine.beginRender()
        Engine.setGain(0, 1f, 1f)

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
        signal("STOP")
        val let = System.nanoTime()
        Engine.setPlugin(0, 0)
        Engine.render(block)
        Engine.endRender()
        Engine.freePlugin(again)
        Engine.setPlugin(0, 0) // the engine keeps the last one until the next change
        assertTrue("letting go of one that hangs does not wait", System.nanoTime() - let < 500_000_000)
        signal("CONT")
        Thread.sleep(500) // it says how many blocks were late
    }
}
