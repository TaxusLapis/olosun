package io.github.taxuslapis.olosun

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class CatalogTest {
    // sha256 of "abc"
    private val hash = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"

    private fun entry(url: String = "https://example.org/a", sha: String = hash, size: Int = 3) =
        """{"name":"A","author":"b","license":"MIT","url":"$url","sha256":"$sha","size":$size}"""

    @Test fun onlyCompleteHttpsEntriesAreTaken() {
        val entries = listOf(entry(), entry(url = "http://example.org/a"), entry(sha = "12"), entry(size = 0), "7")
        val parsed = parseCatalog("""{"plugins":[${entries.joinToString(",")}]}""")
        assertEquals(listOf("A"), parsed.map { it.name })
        assertTrue(parsed[0].matches("abc".toByteArray()))
        assertFalse(parsed[0].matches("abd".toByteArray()))
    }

    @Test fun theCatalogInTheRepositoryIsUsable() {
        val text = File("../catalog.json").readText()
        assertEquals(parseCatalog(text).size, org.json.JSONObject(text).getJSONArray("plugins").length())
    }
}
