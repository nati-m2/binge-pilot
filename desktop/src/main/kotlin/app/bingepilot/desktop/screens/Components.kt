package app.bingepilot.desktop.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.bingepilot.core.Item
import app.bingepilot.core.ItemType
import app.bingepilot.desktop.Container
import app.bingepilot.desktop.Pal
import coil3.compose.AsyncImage

/** Episode still or poster with its name; [current] keeps its name in the accent colour. */
@Composable
fun ItemCard(app: Container, item: Item, modifier: Modifier = Modifier, current: Boolean = false, onOpen: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val wide = item.type == ItemType.Episode
    val w = if (wide) 320.dp else 180.dp
    val h = if (wide) 180.dp else 270.dp
    val ref = if (wide) item.thumb else item.thumb ?: item.parentThumb
    val url = app.server?.imageUrl(ref, if (wide) 640 else 300, if (wide) 360 else 450, 0)
    Column(Modifier.width(w)) {
        Box(modifier.size(w, h).clip(RoundedCornerShape(10.dp)).background(Pal.Surface)
            .border(3.dp, if (focused) Pal.Accent else Color.Transparent, RoundedCornerShape(10.dp))
            .onFocusChanged { focused = it.isFocused }.clickable(onClick = onOpen)) {
            if (url != null) AsyncImage(url, item.title, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            if (item.isWatched) Text("✓", Modifier.align(Alignment.TopEnd).padding(8.dp)
                .background(Pal.Accent, RoundedCornerShape(6.dp)).padding(horizontal = 7.dp, vertical = 1.dp),
                color = Pal.OnAccent, fontSize = 15.sp, fontWeight = FontWeight.Bold)
            item.progress?.let {
                Box(Modifier.align(Alignment.BottomStart).fillMaxWidth(it).height(5.dp).background(Pal.Accent))
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(if (wide) item.showTitle ?: item.title else item.title, color = if (focused || current) Pal.Accent else Pal.Text,
            fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (wide) Text("S${item.parentIndex ?: 0} · E${item.index ?: 0}  ${item.title}", color = Pal.Dim, fontSize = 14.sp,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** A titled row of cards, scrolled to [currentId]. [focusFirst]: its first card takes the keys when the screen opens. */
@Composable
fun CardRow(app: Container, title: String, items: List<Item>, currentId: String? = null, focusFirst: Boolean = false,
            onOpen: (Item) -> Unit) {
    if (items.isEmpty()) return
    val list = rememberLazyListState((items.indexOfFirst { it.id == currentId } - 1).coerceAtLeast(0))
    val first = remember { FocusRequester() }
    Column {
        Text(title, color = Pal.Text, fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(12.dp))
        LazyRow(state = list, horizontalArrangement = Arrangement.spacedBy(20.dp), contentPadding = PaddingValues(end = 56.dp)) {
            itemsIndexed(items) { i, item ->
                ItemCard(app, item, if (i == 0) Modifier.focusRequester(first) else Modifier, item.id == currentId) { onOpen(item) }
            }
        }
    }
    if (focusFirst) LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
}

@Composable
fun ActionButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    var focused by remember { mutableStateOf(false) }
    Text(text, modifier.clip(RoundedCornerShape(8.dp)).background(if (focused) Pal.Accent else Pal.Surface)
        .onFocusChanged { focused = it.isFocused }.clickable(onClick = onClick).padding(horizontal = 26.dp, vertical = 14.dp),
        color = if (focused) Pal.OnAccent else Pal.Text, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
}
