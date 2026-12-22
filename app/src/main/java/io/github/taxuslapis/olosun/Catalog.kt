package io.github.taxuslapis.olosun

import org.json.JSONObject
import java.net.URL
import java.security.MessageDigest

/** The list of plugins tried on a tablet, kept in the app's own repository. */
const val CATALOG_URL = "https://raw.githubusercontent.com/TaxusLapis/olosun/main/catalog.json"
const val MAX_CATALOG_BYTES = 256 * 1024

/** A plugin file that can be fetched; [sha256] pins the very bytes that were tried. */
data class CatalogEntry(
    val name: String, val author: String, val license: String,
    val url: String, val sha256: String, val size: Int,
)

/** Entries that are not complete and fetchable are left out; a text that is no catalog throws. */
fun parseCatalog(text: String): List<CatalogEntry> {
    val list = JSONObject(text).getJSONArray("plugins")
    return (0 until list.length()).mapNotNull { i ->
        val o = list.optJSONObject(i) ?: return@mapNotNull null
        CatalogEntry(
            o.optString("name").trim().take(60), o.optString("author").take(60), o.optString("license").take(40),
            o.optString("url"), o.optString("sha256").lowercase(), o.optInt("size"),
        ).takeIf {
            it.name.isNotEmpty() && it.url.startsWith("https://") && it.size in 1..MAX_PLUGIN_BYTES &&
                it.sha256.length == 64 && it.sha256.all { c -> c in '0'..'9' || c in 'a'..'f' }
        }
    }
}

fun CatalogEntry.matches(bytes: ByteArray): Boolean =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) } == sha256

/** Off the interface thread. HTTPS only; a redirect to plain HTTP is not followed. */
fun fetch(url: String, limit: Int): ByteArray {
    require(url.startsWith("https://"))
    val connection = URL(url).openConnection() as java.net.HttpURLConnection
    connection.connectTimeout = 15_000
    connection.readTimeout = 30_000
    try {
        require(connection.responseCode == 200) { "HTTP ${connection.responseCode}" }
        val bytes = connection.inputStream.use { it.readNBytes(limit + 1) }
        require(bytes.size <= limit) { "file too large" }
        return bytes
    } finally {
        connection.disconnect()
    }
}
