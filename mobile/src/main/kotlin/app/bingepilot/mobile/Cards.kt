package app.bingepilot.mobile

import android.content.Context
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.bingepilot.R
import app.bingepilot.core.Item
import app.bingepilot.core.ItemType
import app.bingepilot.core.Tag
import app.bingepilot.player.PlayerActivity
import app.bingepilot.ui.LocalNav
import app.bingepilot.ui.Screen
import app.bingepilot.ui.ServerImage
import app.bingepilot.ui.cardTitle
import app.bingepilot.ui.screens.openItem

/** A wide picture of it: the frame of an episode, the art of a film. */
fun Item.wide() = if (type == ItemType.Episode) thumb ?: backdropPath else backdropPath ?: thumb

fun playItem(ctx: Context, m: Item, fromStart: Boolean = false) = PlayerActivity.start(ctx, m.id, if (fromStart) 0 else m.resumeMs ?: 0)

/** "9 min left" for one in progress, else null. */
@Composable
fun leftText(m: Item): String? {
    val d = m.durationMs ?: return null; val at = m.resumeMs?.takeIf { it > 0 } ?: return null
    val min = ((d - at + 30_000) / 60_000).toInt().coerceAtLeast(1)
    return if (min == 1) stringResource(R.string.m_left_one) else stringResource(R.string.m_left, min)
}

@Composable
fun lengthText(ms: Long): String {
    val min = ((ms + 30_000) / 60_000).toInt().coerceAtLeast(1)
    return if (min >= 60) stringResource(R.string.hours_minutes, min / 60, min % 60) else stringResource(R.string.minutes, min)
}

@Composable
fun episodeText(m: Item) = stringResource(R.string.season_episode, m.parentIndex ?: 0, m.index ?: 0)

/** The line under a card: which episode, or the year. */
@Composable
fun underText(m: Item): String? = if (m.type == ItemType.Episode) episodeText(m) else m.year?.toString()

/** A picture and the words under it, one thing to press; the ripple stays in the picture. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Card(width: Dp, height: Dp, corner: Dp, onClick: () -> Unit, onLong: (() -> Unit)?, title: String, under: String?, picture: @Composable BoxScope.() -> Unit) {
    val touch = remember { MutableInteractionSource() }
    Column(Modifier.width(width).combinedClickable(touch, null, role = Role.Button, onLongClick = onLong, onClick = onClick)) {
        Box(Modifier.size(width, height).clip(RoundedCornerShape(corner)).indication(touch, LocalIndication.current), content = picture)
        Under(title, under)
    }
}

@Composable
fun Poster(m: Item, width: Dp, onClick: () -> Unit, onLong: (() -> Unit)? = null, under: String? = underText(m), dim: Boolean = false) =
    Card(width, width * 1.5f, 10.dp, onClick, onLong, cardTitle(m), under) {
        ServerImage(m.posterPath, 300, 450, Modifier.fillMaxSize())
        if (dim) Box(Modifier.fillMaxSize().background(Color(0x990F1115)))
        val left = m.unwatchedLeaves
        if (m.isWatched) Seen()
        else if ((m.type == ItemType.Show || m.type == ItemType.Season) && left != null && left > 0)
            Box(Modifier.align(Alignment.TopEnd).padding(6.dp).heightIn(min = 20.dp).widthIn(min = 20.dp)
                .background(Color(0xD90F1115), RoundedCornerShape(10.dp)).padding(horizontal = 6.dp), contentAlignment = Alignment.Center) {
                Txt("$left", 12f, 700, line = 1.2f)
            }
        Watched(m.progress)
    }

@Composable
fun Under(title: String, sub: String?) {
    Spacer(Modifier.height(7.dp))
    Txt(title, 13.5f, 500, lines = 1, line = 1.25f, content = true, modifier = Modifier.fillMaxWidth())
    if (sub != null) Txt(sub, 12f, color = P.Dim, lines = 1, line = 1.25f, modifier = Modifier.fillMaxWidth())
}

@Composable
fun Thumb(m: Item, onClick: () -> Unit, onLong: (() -> Unit)? = null, width: Dp = 178.dp) =
    Card(width, 100.dp, 12.dp, onClick, onLong, cardTitle(m), underText(m)) {
        ServerImage(m.wide(), 480, 270, Modifier.fillMaxSize())
        if (m.isWatched) Seen()
        Watched(m.progress)
    }

/** A row of posters, edge to edge. */
@Composable
fun Posters(items: List<Item>, onLong: (Item) -> Unit, modifier: Modifier = Modifier, width: Dp = 116.dp) {
    val nav = LocalNav.current
    LazyRow(modifier.fillMaxWidth(), contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        items(items, key = { it.id }) { m -> Poster(m, width, { openItem(nav, m) }, { onLong(m) }) }
    }
}

/** Actors as circles; one opens what they appear in. */
@Composable
fun Cast(people: List<Tag>, modifier: Modifier = Modifier) {
    val nav = LocalNav.current
    LazyRow(modifier.fillMaxWidth(), contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        items(people.take(20)) { r ->
            Column(Modifier.width(76.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Face(r, 76.dp, Modifier.tap(CircleShape, enabled = r.id != null) { r.id?.let { nav.push(Screen.Person(it, r.name, r.thumb)) } })
                Txt(r.name, 12f, lines = 2, line = 1.2f, align = TextAlign.Center, content = true, modifier = Modifier.padding(top = 6.dp).fillMaxWidth())
            }
        }
    }
}

@Composable
fun Face(r: Tag, size: Dp, modifier: Modifier = Modifier) =
    if (r.thumb != null) ServerImage(r.thumb, 208, 208, modifier.size(size).clip(CircleShape))
    else Box(modifier.size(size).clip(CircleShape).background(P.Hi), contentAlignment = Alignment.Center) { Txt(r.name.take(1), 22f, 600, P.Dim) }
