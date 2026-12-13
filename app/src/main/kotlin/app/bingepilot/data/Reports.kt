package app.bingepilot.data

import android.content.Context
import java.io.File

/** Diagnostics reports are a PC feature for now (the desktop app has the real one); the TV shows no button. */
object Reports {
    const val available = false
    suspend fun save(ctx: Context, message: String?): Result<File> = Result.failure(UnsupportedOperationException())
    fun show(file: File) {}
}
