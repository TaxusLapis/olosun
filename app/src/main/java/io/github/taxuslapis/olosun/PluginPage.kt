package io.github.taxuslapis.olosun

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/** A knob for every parameter of the track's plugin. */
@Composable
fun PluginPage(daw: Daw, track: Track, modifier: Modifier = Modifier) {
    val ref = track.plugin ?: return
    val params = daw.pluginParams(track)
    if (params.isNullOrEmpty()) {
        Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            val text = if (params == null) R.string.plugin_missing else R.string.plugin_no_knobs
            Text(stringResource(text, ref.name), color = Dim, textAlign = TextAlign.Center, modifier = Modifier.padding(24.dp))
        }
        return
    }
    fun change(param: PluginParam, value: Float): (Song) -> Song = { song ->
        song.updateTrack(track.id) { t ->
            t.copy(plugin = t.plugin?.let { it.copy(params = it.params + (param.id to value.toDouble())) })
        }
    }
    Column(modifier.fillMaxSize()) {
        Heading(ref.name)
        LazyVerticalGrid(
            GridCells.Adaptive(128.dp), Modifier.fillMaxSize().padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(params, key = { it.id }) { param ->
                Knob(
                    param, ref.params[param.id]?.toFloat() ?: param.preset, param.name, trackColor(track.id),
                    format = { if (param.stepped) it.roundToInt().toString() else "%.2f".format(it) },
                    hear = { daw.hear(change(param, it)) }, commit = { daw.edit(change(param, it)) },
                    stepped = param.stepped,
                )
            }
        }
    }
}
