package android.graphics

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap

class Bitmap(internal val image: ImageBitmap)

object BitmapFactory {
    fun decodeByteArray(data: ByteArray, offset: Int, length: Int): Bitmap? = runCatching {
        Bitmap(org.jetbrains.skia.Image.makeFromEncoded(data.copyOfRange(offset, offset + length)).toComposeImageBitmap())
    }.getOrNull()
}
