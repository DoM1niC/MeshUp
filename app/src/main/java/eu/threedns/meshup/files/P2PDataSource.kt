package eu.threedns.meshup.files

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import java.io.IOException
import java.io.InterruptedIOException

/**
 * Liest eine P2P-Datei für ExoPlayer — auch während sie noch lädt. Fehlt ein
 * Block, wird er vorrangig angefordert und der Lesethread wartet, bis er da ist
 * (ExoPlayer zeigt solange „Puffern"). So lässt sich ein Video direkt vom
 * anderen Gerät streamen und beliebig spulen.
 */
class P2PDataSource(private val transfers: FileTransfers, private val fileId: String) : BaseDataSource(true) {
    private var uri: Uri? = null
    private var position = 0L
    private var remaining = 0L
    private var opened = false
    private var cachedIndex = -1
    private var cached: ByteArray? = null

    override fun open(dataSpec: DataSpec): Long {
        uri = dataSpec.uri
        transferInitializing(dataSpec)
        val size = transfers.size(fileId)
        if (size <= 0) throw IOException("Datei unbekannt")
        position = dataSpec.position
        if (position > size) throw IOException("Position hinter Dateiende")
        remaining = if (dataSpec.length != C.LENGTH_UNSET.toLong()) dataSpec.length else size - position
        transfers.setPlayhead(fileId, position)
        opened = true
        transferStarted(dataSpec)
        return remaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (remaining <= 0) return C.RESULT_END_OF_INPUT
        val chunkSize = transfers.chunkSize(fileId)
        val index = (position / chunkSize).toInt()
        if (index != cachedIndex) {
            transfers.setPlayhead(fileId, position)
            while (!transfers.awaitChunk(fileId, index, 400)) {
                if (Thread.currentThread().isInterrupted || !opened) throw InterruptedIOException()
                // Inzwischen gelöscht: awaitChunk kehrt dann sofort zurück – ohne das drehte die Schleife ohne Pause weiter.
                if (transfers.size(fileId) <= 0) throw IOException("Datei gelöscht")
            }
            cached = transfers.readPlain(fileId, index) ?: throw IOException("Block $index nicht lesbar")
            cachedIndex = index
        }
        val data = cached!!
        val within = (position - index.toLong() * chunkSize).toInt()
        val n = minOf(length.toLong(), remaining, (data.size - within).toLong()).toInt()
        if (n <= 0) return C.RESULT_END_OF_INPUT
        System.arraycopy(data, within, buffer, offset, n)
        position += n
        remaining -= n
        bytesTransferred(n)
        return n
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        if (opened) {
            opened = false
            transferEnded()
        }
        cached = null
        cachedIndex = -1
        uri = null
    }

    class Factory(private val transfers: FileTransfers, private val fileId: String) : DataSource.Factory {
        override fun createDataSource(): DataSource = P2PDataSource(transfers, fileId)
    }
}
