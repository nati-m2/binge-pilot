package app.bingepilot.player

import android.net.Uri
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import app.bingepilot.core.TsContinuity

/**
 * Direct .ts files (not .m2ts) go through [TsContinuity]: a repeated continuity counter at an HLS seam made
 * TsExtractor drop the keyframe's first packet (blocky picture for ~3s). Everything else passes as is.
 */
@OptIn(UnstableApi::class)
class TsFixDataSource(private val upstream: DataSource) : DataSource {
    private var reader: TsContinuity.Reader? = null

    override fun addTransferListener(transferListener: TransferListener) = upstream.addTransferListener(transferListener)

    override fun open(dataSpec: DataSpec): Long {
        val n = upstream.open(dataSpec)
        reader = if (TsContinuity.applies(dataSpec.uri.path))
            TsContinuity.Reader(dataSpec.position) { b, o, l -> upstream.read(b, o, l).let { if (it == C.RESULT_END_OF_INPUT) -1 else it } }
        else null
        return n
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val r = reader ?: return upstream.read(buffer, offset, length)
        return r.read(buffer, offset, length).let { if (it < 0) C.RESULT_END_OF_INPUT else it }
    }

    override fun getUri(): Uri? = upstream.uri

    override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders

    override fun close() {
        reader?.ts?.fixed?.takeIf { it > 0 }?.let { Log.d("Media3Engine", "ts: $it continuity counters fixed") }
        reader = null
        upstream.close()
    }

    class Factory(private val upstream: DataSource.Factory) : DataSource.Factory {
        override fun createDataSource(): DataSource = TsFixDataSource(upstream.createDataSource())
    }
}
