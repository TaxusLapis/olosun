package io.github.taxuslapis.olosun

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

/** The scale designer: twelve switches or a formula, a name, and the user's own scales. */
@Composable
fun ScaleDialog(daw: Daw, close: () -> Unit) {
    val song = daw.song
    var mask by rememberSaveable { mutableIntStateOf(song.scale.mask) }
    var formula by rememberSaveable { mutableStateOf("") }
    var name by rememberSaveable { mutableStateOf("") }
    val german = stringArrayResource(R.array.note_names).last() == "H"
    val spelling = spell(song.keyRoot, mask)
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { daw.importScales(it) }
    // a factory name stays with the factory scale
    val free = name.isNotBlank() && factoryScales.none { it.name.equals(name.trim(), ignoreCase = true) }

    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(R.string.scale_designer)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for (row in (0..11).chunked(6)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        for (degree in row) {
                            TextKey(spelling.name(song.keyRoot + degree, german), Modifier.weight(1f), on = mask.has(degree), inset = 0.dp) {
                                if (degree != 0) mask = mask xor (1 shl degree)
                            }
                        }
                    }
                }
                OutlinedTextField(
                    formula, { formula = it; parseFormula(it)?.let { parsed -> mask = parsed } }, Modifier.fillMaxWidth(),
                    singleLine = true, label = { Text(stringResource(R.string.formula)) },
                    placeholder = { Text("2 2 1 2 2 2 1") }, isError = formula.isNotBlank() && parseFormula(formula) == null,
                )
                OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(stringResource(R.string.scale_name)) })
                LazyColumn(Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    items(daw.ownScales, key = { it.name }) { own ->
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            TextKey(own.name, Modifier.weight(1f)) { mask = own.mask; name = own.name }
                            IconKey(R.drawable.ic_delete, stringResource(R.string.delete)) { daw.deleteScale(own) }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = free,
                onClick = {
                    val scale = MusicScale(name.trim(), mask)
                    daw.saveScale(scale)
                    daw.edit { it.copy(scale = scale) }
                    close()
                },
            ) { Text(stringResource(R.string.save)) }
        },
        dismissButton = {
            TextButton(onClick = { importer.launch(arrayOf("application/json", "application/octet-stream")) }) {
                Text(stringResource(R.string.load_file))
            }
            TextButton(onClick = close) { Text(stringResource(R.string.close)) }
        },
    )
}
