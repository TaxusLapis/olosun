package io.github.taxuslapis.olosun

import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.GZIPOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

private val wasm = byteArrayOf(0, 'a'.code.toByte(), 's'.code.toByte(), 'm'.code.toByte(), 1, 0, 0, 0)

private fun bundle(vararg files: Pair<String, ByteArray>): ByteArray {
    val out = ByteArrayOutputStream()
    GZIPOutputStream(out).use { zip ->
        for ((name, data) in files) {
            val header = ByteArray(512)
            name.toByteArray().copyInto(header)
            "%011o".format(data.size).toByteArray().copyInto(header, 124)
            header[156] = '0'.code.toByte()
            zip.write(header)
            zip.write(data)
            zip.write(ByteArray((512 - data.size % 512) % 512))
        }
        zip.write(ByteArray(1024))
    }
    return out.toByteArray()
}

class PluginTest {
    @get:Rule
    val temp = TemporaryFolder()

    private fun files() = PluginFiles(temp.newFolder("plugins"))

    @Test
    fun aBundleFromTarKeepsItsFilesBesideTheModule() {
        val files = files()
        val id = files.add(javaClass.getResource("/bundle.tar.gz")!!.readBytes())
        assertTrue(files.has(id))
        assertEquals("<p>ui</p>", File(files.folder(id), "ui/index.html").readText().trim())
    }

    @Test
    fun aNameThatLeavesTheFolderIsRefused() {
        val files = files()
        assertThrows(IllegalArgumentException::class.java) {
            files.add(bundle("module.wasm" to wasm, "../../escape" to wasm))
        }
        assertFalse(File(temp.root, "escape").exists())
    }

    @Test
    fun aBundleWithoutAModuleIsRefused() {
        assertThrows(IllegalArgumentException::class.java) { files().add(bundle("readme" to wasm)) }
    }

    @Test
    fun aBareModuleIsStillTaken() {
        val files = files()
        assertTrue(files.has(files.add(wasm)))
    }
}
