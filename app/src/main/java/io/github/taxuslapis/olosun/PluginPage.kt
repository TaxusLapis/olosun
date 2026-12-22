package io.github.taxuslapis.olosun

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/** The plugin's own screen, or a knob for every parameter. */
@Composable
fun PluginPage(daw: Daw, track: Track, modifier: Modifier = Modifier) {
    val ref = track.plugin ?: return
    val params = daw.pluginParams(track)
    var knobs by rememberSaveable(track.id) { mutableStateOf(false) }
    val screen = daw.hasScreen(track)
    if (params == null || params.isEmpty() && !screen) {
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
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { Heading(ref.name) }
            if (screen) TextButton(onClick = { knobs = !knobs }) {
                Text(stringResource(if (knobs) R.string.plugin_screen else R.string.plugin_knobs))
            }
        }
        val view = daw.pluginView(track)
        if (view != null && !knobs) PluginView(daw, track, view, Modifier.fillMaxSize())
        else if (screen && !knobs) PluginScreen(daw, track, params, Modifier.fillMaxSize())
        else LazyVerticalGrid(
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
