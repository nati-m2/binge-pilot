package androidx.compose.ui.res

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.toComposeImageBitmap
import app.bingepilot.desktop.Strings

@Composable fun stringResource(id: Int): String = Strings.get(id)
@Composable fun stringResource(id: Int, vararg args: Any?): String = Strings.get(id, *args)

/** The only picture the screens use: the app's mark. */
private val mark: ImageBitmap by lazy {
    val bytes = Strings::class.java.getResourceAsStream("/res/drawable-nodpi/ic_launcher_fg.png")!!.use { it.readBytes() }
    org.jetbrains.skia.Image.makeFromEncoded(bytes).toComposeImageBitmap()
}
@Composable fun painterResource(id: Int): Painter = BitmapPainter(mark, filterQuality = FilterQuality.High)
@Composable fun ImageBitmap.Companion.imageResource(id: Int): ImageBitmap = mark
