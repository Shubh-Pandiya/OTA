package com.example.otaapplication.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.otaapplication.data.GlobalSearchIndex
import com.example.otaapplication.data.SearchHit
import com.example.otaapplication.data.SearchKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private const val RESULTS_PER_GROUP = 50

@Composable
internal fun GlobalSearchScreen(
    query: String,
    onQueryChange: (String) -> Unit,
    revision: Any,
    load: () -> GlobalSearchIndex,
    onError: (Exception) -> Unit,
    onOpen: (SearchHit) -> Unit,
    modifier: Modifier = Modifier
) {
    val focus = LocalFocusManager.current
    var attempt by remember { mutableIntStateOf(0) }
    var index by remember(revision, attempt) { mutableStateOf<GlobalSearchIndex?>(null) }
    var failed by remember(revision, attempt) { mutableStateOf(false) }
    LaunchedEffect(revision, attempt) {
        try {
            index = withContext(Dispatchers.IO) { load() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            onError(e)
            failed = true
        }
    }

    var results by remember(index, query) { mutableStateOf<Map<SearchKind, List<SearchHit>>?>(null) }
    LaunchedEffect(index, query) {
        val snapshot = index ?: return@LaunchedEffect
        if (query.isBlank()) return@LaunchedEffect
        delay(120)
        results = withContext(Dispatchers.Default) { snapshot.find(query, RESULTS_PER_GROUP) }
    }

    Column(modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        OutlinedTextField(
            value = query,
            onValueChange = onQueryChange,
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Search orders, bills and advices") },
            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
            trailingIcon = if (query.isNotEmpty()) {
                { IconButton(onClick = { onQueryChange("") }) { Icon(Icons.Default.Close, "Clear search") } }
            } else null,
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() })
        )
        val matches = results
        when {
            failed -> {
                Text("Couldn't search local records.")
                TextButton(onClick = { attempt++ }) { Text("Retry") }
            }
            query.isBlank() -> Text(
                "Try a record number, party, particulars, LR (bilty) number, transport, cheque or transaction number, or amount.",
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            matches == null -> CircularProgressIndicator(Modifier.padding(8.dp))
            matches.isEmpty() -> Text("No matching records.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            else -> LazyColumn(Modifier.weight(1f)) {
                SearchKind.entries.forEach { kind ->
                    val group = matches[kind].orEmpty()
                    if (group.isEmpty()) return@forEach
                    item(key = kind) {
                        Text(kind.title, Modifier.padding(vertical = 8.dp), style = MaterialTheme.typography.titleMedium)
                    }
                    items(group.take(RESULTS_PER_GROUP), key = { "${it.kind}:${it.id}" }) { hit ->
                        ListItem(
                            headlineContent = { Text(hit.number) },
                            supportingContent = if (hit.subtitle.isNotBlank()) {
                                { Text(hit.subtitle, maxLines = 2, overflow = TextOverflow.Ellipsis) }
                            } else null,
                            modifier = Modifier.clickable { focus.clearFocus(); onOpen(hit) }
                        )
                        HorizontalDivider()
                    }
                    if (group.size > RESULTS_PER_GROUP) item(key = "${kind}:more") {
                        Text("Showing the first $RESULTS_PER_GROUP. Refine your search for more.",
                            Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}
