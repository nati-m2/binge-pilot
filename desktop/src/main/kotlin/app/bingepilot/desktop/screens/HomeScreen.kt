package app.bingepilot.desktop.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.bingepilot.core.Item
import app.bingepilot.core.ItemType
import app.bingepilot.core.LibraryType
import app.bingepilot.desktop.Container
import app.bingepilot.desktop.Pal
import coil3.compose.AsyncImage

private class Row(val title: String, val items: List<Item>)

/** Continue watching, then recently added for each library: the TV home without the tiles yet. */
@Composable
fun HomeScreen(app: Container, signOut: () -> Unit) {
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
                items(rows!!) { row ->
                    Column {
                        Text(row.title, color = Pal.Text, fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.height(12.dp))
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(20.dp), contentPadding = PaddingValues(end = 56.dp)) {
                            items(row.items) { Card(app, it) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Card(app: Container, item: Item) {
    var focused by remember { mutableStateOf(false) }
    val wide = item.type == ItemType.Episode
    val w = if (wide) 320.dp else 180.dp
    val h = if (wide) 180.dp else 270.dp
    val ref = if (wide) item.thumb else item.thumb ?: item.parentThumb
    val url = app.server?.imageUrl(ref, if (wide) 640 else 300, if (wide) 360 else 450, 0)
    Column(Modifier.width(w)) {
        Box(Modifier.size(w, h).clip(RoundedCornerShape(10.dp)).background(Pal.Surface)
            .border(3.dp, if (focused) Pal.Accent else Color.Transparent, RoundedCornerShape(10.dp))
            .onFocusChanged { focused = it.isFocused }.focusable().clickable { }) {
            if (url != null) AsyncImage(url, item.title, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            val d = item.durationMs; val r = item.resumeMs
            if (d != null && r != null && d > 0) Box(Modifier.align(androidx.compose.ui.Alignment.BottomStart)
                .fillMaxWidth(r.toFloat() / d).height(5.dp).background(Pal.Accent))
        }
        Spacer(Modifier.height(8.dp))
        Text(if (wide) item.showTitle ?: item.title else item.title, color = if (focused) Pal.Accent else Pal.Text,
            fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (wide) Text("S${item.parentIndex ?: 0} · E${item.index ?: 0}  ${item.title}", color = Pal.Dim, fontSize = 14.sp,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
