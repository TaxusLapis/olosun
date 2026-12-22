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
import androidx.compose.ui.unit.dp

/** The plugins of the online catalog; a tap fetches one and puts it on a new track. */
@Composable
fun CatalogDialog(daw: Daw, close: () -> Unit) {
    LaunchedEffect(Unit) { daw.loadCatalog() }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(R.string.catalog_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                val entries = daw.catalog?.getOrNull()
                when {
                    daw.catalog == null -> Text(stringResource(R.string.catalog_loading))
                    entries == null -> Text(stringResource(R.string.catalog_failed))
                    entries.isEmpty() -> Text(stringResource(R.string.catalog_empty))
                    else -> entries.forEach { entry ->
                        Column(
                            Modifier.fillMaxWidth().clickable { daw.addFromCatalog(entry); close() }.padding(vertical = 12.dp),
                        ) {
                            Text(entry.name, style = MaterialTheme.typography.titleMedium)
                            Text(
                                listOf(entry.author, entry.license, "${(entry.size + 1023) / 1024} KB")
                                    .filter { it.isNotEmpty() }.joinToString(" · "),
                                color = Dim, style = MaterialTheme.typography.bodySmall,
                            )
                        }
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
