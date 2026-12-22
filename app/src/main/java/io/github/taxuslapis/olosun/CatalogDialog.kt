package io.github.taxuslapis.olosun

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/** Installed plugins and those of the online catalog; a tap puts one on a new track. */
@Composable
fun CatalogDialog(daw: Daw, close: () -> Unit) {
    LaunchedEffect(Unit) { daw.loadCatalog() }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(R.string.catalog_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (daw.installed.isNotEmpty()) {
                    Section(R.string.catalog_installed)
                    daw.installed.forEach { (ref, maker) -> Entry(ref.name, maker) { daw.addPluginTrack(ref); close() } }
                    Section(R.string.catalog_online)
                }
                val entries = daw.catalog?.getOrNull()
                when {
                    daw.catalog == null -> Text(stringResource(R.string.catalog_loading))
                    entries == null -> Text(stringResource(R.string.catalog_failed))
                    entries.isEmpty() -> Text(stringResource(R.string.catalog_empty))
                    else -> entries.forEach { entry ->
                        val about = listOf(entry.author, entry.license, "${(entry.size + 1023) / 1024} KB")
                        Entry(entry.name, about.filter { it.isNotEmpty() }.joinToString(" · ")) { daw.addFromCatalog(entry); close() }
                    }
                }
            }
        },
        confirmButton = {
            if (daw.catalog?.isFailure == true) TextButton(onClick = daw::loadCatalog) { Text(stringResource(R.string.retry)) }
        },
        dismissButton = { TextButton(onClick = close) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun Section(title: Int) = Text(
    stringResource(title), Modifier.padding(top = 12.dp).semantics { heading() },
    color = Dim, style = MaterialTheme.typography.labelLarge,
)

@Composable
private fun Entry(name: String, about: String, add: () -> Unit) {
    Column(Modifier.fillMaxWidth().clickable(onClick = add).padding(vertical = 12.dp)) {
        Text(name, style = MaterialTheme.typography.titleMedium)
        if (about.isNotEmpty()) Text(about, color = Dim, style = MaterialTheme.typography.bodySmall)
    }
}
