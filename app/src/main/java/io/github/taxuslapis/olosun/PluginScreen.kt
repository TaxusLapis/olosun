package io.github.taxuslapis.olosun

import android.annotation.SuppressLint
import android.util.Base64
import android.util.Log
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.delay

// The plugin's page only ever sees this made-up origin; nothing is fetched from the network.
private const val ORIGIN = "https://plugin.invalid"
private const val HOST_PAGE = "/__olushun__.html"

// A plugin page talks to window.parent (clap.webview), so it sits in a frame and this passes the messages on.
private fun hostPage(uri: String) = """<!doctype html><meta name="viewport" content="width=device-width">
<style>html,body,iframe{margin:0;border:0;width:100%;height:100%;display:block}</style>
<iframe src="${uri.replace("&", "&amp;").replace("\"", "&quot;")}"></iframe>
<script>
const frame = document.querySelector('iframe');
addEventListener('message', e => {
  if (e.source !== frame.contentWindow) return;
  let d = e.data;
  if (ArrayBuffer.isView(d)) d = new Uint8Array(d.buffer, d.byteOffset, d.byteLength);
  else if (d instanceof ArrayBuffer) d = new Uint8Array(d);
  else return;
  let s = '';
  for (const b of d) s += String.fromCharCode(b);
  olushun.send(btoa(s));
});
function deliver(s) {
  frame.contentWindow.postMessage(Uint8Array.from(atob(s), c => c.charCodeAt(0)).buffer, '*');
}
</script>"""

/** The page's own handle on the plugin; [use] does nothing once it is closed. */
private class PluginHandle(private var handle: Long) {
    @Synchronized fun <T> use(block: (Long) -> T): T? = if (handle == 0L) null else block(handle)

    @Synchronized fun close() {
        if (handle == 0L) return
        Engine.pageClose(handle)
        Engine.freePlugin(handle)
        handle = 0
    }
}

private fun response(type: String, data: ByteArray?): WebResourceResponse {
    val mime = type.substringBefore(';').trim()
    val headers = mapOf(
        "Content-Security-Policy" to "default-src 'self' 'unsafe-inline' 'unsafe-eval' data: blob:",
        "Cache-Control" to "no-store",
    )
    return if (data == null) WebResourceResponse("text/plain", "utf-8", 404, "Not Found", headers, ByteArray(0).inputStream())
    else WebResourceResponse(mime, "utf-8", 200, "OK", headers, data.inputStream())
}

/** The screen a plugin brings itself, in a web view. */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun PluginScreen(daw: Daw, track: Track, loaded: Any, modifier: Modifier = Modifier) {
    val plugin = remember(loaded) { PluginHandle(daw.sharePlugin(track)) }
    val uri = remember(plugin) { plugin.use(Engine::pageUri).orEmpty() }
    val web = remember(plugin) { arrayOfNulls<WebView>(1) }
    DisposableEffect(plugin) {
        onDispose {
            daw.keepTurned()
            plugin.close()
        }
    }
    LaunchedEffect(plugin) {
        var quiet = 0
        while (true) {
            plugin.use(Engine::pagePoll)?.forEach {
                web[0]?.evaluateJavascript("deliver('${Base64.encodeToString(it, Base64.NO_WRAP)}')", null)
            }
            // a turn of a knob becomes one edit once it has come to rest
            if (daw.followPlugin(track)) quiet = 0 else if (++quiet == 10) daw.keepTurned()
            delay(33)
        }
    }
    AndroidView(
        modifier = modifier,
        factory = { context ->
            WebView(context).apply {
                layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                settings.javaScriptEnabled = true
                settings.blockNetworkLoads = true
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                // any frame of the page can reach this; all it can do is talk to its own plugin
                addJavascriptInterface(object {
                    @JavascriptInterface fun send(message: String) {
                        if (message.length > 2_000_000) return
                        val bytes = runCatching { Base64.decode(message, Base64.DEFAULT) }.getOrNull() ?: return
                        post { plugin.use { Engine.pageReceive(it, bytes) } }
                    }
                }, "olushun")
                webViewClient = object : WebViewClient() {
                    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
                        val url = request.url
                        val path = url.path.orEmpty()
                        if ("${url.scheme}://${url.authority}" != ORIGIN) return response("", null)
                        if (path == HOST_PAGE) return response("text/html", hostPage(uri).toByteArray())
                        val type = arrayOfNulls<String>(1)
                        val data = plugin.use { Engine.pageResource(it, path, type) }
                        if (data == null) Log.w("Olosun", "plugin page: no $path")
                        return response(type[0].orEmpty(), data)
                    }

                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true
                }
                web[0] = this
                loadUrl(ORIGIN + HOST_PAGE)
            }
        },
        onRelease = {
            web[0] = null
            it.destroy()
        },
    )
}
