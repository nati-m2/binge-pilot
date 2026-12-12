package android.net

import java.io.File

class Uri private constructor(private val text: String) {
    /** Of a file on this computer: its Windows path. */
    val path: String? get() = runCatching {
        val u = java.net.URI(text)
        if (u.scheme == "file") File(u.path).path else u.path
    }.getOrNull()
    override fun toString() = text

    companion object {
        fun parse(text: String) = Uri(text)
        fun fromFile(f: File) = Uri("file://" + f.absoluteFile.toURI().rawPath)
    }
}
