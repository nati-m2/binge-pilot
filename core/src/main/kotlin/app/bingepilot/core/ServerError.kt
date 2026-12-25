package app.bingepilot.core

import java.io.IOException

/** The server answered, with an error ([code]: HTTP). Any other IOException from a server call: it did not answer. */
abstract class ServerError(val code: Int, message: String) : IOException(message)

/** The server can't be reached: no network, no answer, or what stands before it (or a server still starting) says it is away. */
val Throwable.isAway get() = if (this is ServerError) awayCode(code) else this is IOException

/** HTTP codes that say "not now" rather than something about what was asked for. */
fun awayCode(code: Int) = code in 502..504
