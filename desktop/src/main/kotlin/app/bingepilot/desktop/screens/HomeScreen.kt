package app.bingepilot.desktop.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.bingepilot.core.Item
import app.bingepilot.core.LibraryType
import app.bingepilot.desktop.Container
import app.bingepilot.desktop.Pal
import app.bingepilot.desktop.Screen
import kotlinx.coroutines.launch

private class Row(val title: String, val items: List<Item>)

/** Continue watching, then recently added for each library: the TV home without the tiles yet. */
@Composable
fun HomeScreen(app: Container, open: (Screen) -> Unit, signOut: () -> Unit) {
    val scope = rememberCoroutineScope()
    var rows by remember { mutableStateOf<List<Row>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        runCatching {
            val c = app.config
            val srv = app.server ?: run {
                val uri = c.serverUri; val t = c.serverToken
                if (uri != null && t != null) app.connect(uri, t) else if (app.connectFirst()) app.server!! else error("No server")
            }
            val out = mutableListOf(Row("Continue watching", srv.continueWatching(20)))
            for (lib in srv.libraries().filter { it.type != LibraryType.PersonalList })
                out += Row("Recently added · ${lib.title}", srv.recentlyAdded(lib, 20))
            rows = out.filter { it.items.isNotEmpty() }
        }.onFailure { error = it.message ?: it.toString() }
    }
    Column(Modifier.fillMaxSize().padding(start = 56.dp, top = 32.dp)) {
        Row(Modifier.fillMaxWidth().padding(end = 56.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("Binge Pilot", color = Pal.Text, fontSize = 28.sp, fontWeight = FontWeight.Bold)
            Text(app.config.serverName ?: "", color = Pal.Dim, fontSize = 18.sp,
                modifier = Modifier.clickable(onClick = signOut))
        }
        Spacer(Modifier.height(24.dp))
        when {
            error != null -> Text("Could not load: $error", color = Pal.Dim, fontSize = 20.sp)
            rows == null -> Text("Loading…", color = Pal.Dim, fontSize = 20.sp)
            else -> LazyColumn(verticalArrangement = Arrangement.spacedBy(28.dp), contentPadding = PaddingValues(bottom = 48.dp)) {
                itemsIndexed(rows!!) { i, row ->
                    CardRow(app, row.title, row.items, focusFirst = i == 0) { item ->
                        scope.launch { runCatching { screenFor(app.server!!, item) }.getOrNull()?.let(open) }
                    }
                }
            }
        }
    }
}
