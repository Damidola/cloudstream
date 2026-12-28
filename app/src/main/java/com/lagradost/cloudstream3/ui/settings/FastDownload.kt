package com.lagradost.cloudstream3.ui.settings

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicLong

/** Downloads an APK with several connections at once, and only what the installed one lacks */
class FastDownload(client: OkHttpClient, private val url: String) {
    // With HTTP/2 everything would share a single connection
    private val client = client.newBuilder().protocols(listOf(Protocol.HTTP_1_1)).build()

    private companion object {
        const val CONNECTIONS = 6
        const val CHUNK_SIZE = 2L * 1024 * 1024
        const val TAIL_SIZE = 512 * 1024L
        /** In a row without a single byte, about 40 seconds without a connection */
        const val ATTEMPTS = 10
        const val MAX_WAIT = 5000L
        const val BUFFER_SIZE = 64 * 1024
    }

    /** After all redirects */
    @Volatile
    private var directUrl = url

    /** Phones drop connections when they change the network or save power, so this waits for it */
    private suspend fun retry(attempt: Int, error: IOException) {
        if (attempt >= ATTEMPTS) throw error
        // The address after the redirects is only valid for a short time
        directUrl = url
        delay((attempt * 1000L).coerceAtMost(MAX_WAIT))
    }

    private suspend fun requestBytes(range: String, onResponse: (Response) -> Unit = {}): ByteArray {
        var attempt = 0
        while (true) {
            try {
                return request(range).use { response ->
                    onResponse(response)
                    response.body.bytes()
                }
            } catch (e: UnsupportedRange) {
                throw e
            } catch (e: IOException) {
                currentCoroutineContext().ensureActive()
                retry(++attempt, e)
            }
        }
    }

    private class UnsupportedRange : IOException("The server does not send parts of a file")

    private fun request(range: String): Response {
        val request = Request.Builder().url(directUrl).header("Range", "bytes=$range")
            // Otherwise the server could answer with something else than the bytes of the file
            .header("Accept-Encoding", "identity").build()
        val response = client.newCall(request).execute()
        if (response.code != 206) {
            response.close()
            // Trying it again would not change the answer
            if (response.code in setOf(200, 416, 501)) throw UnsupportedRange()
            throw IOException("HTTP ${response.code}")
        }
        return response
    }

    private fun readTail(file: File): Pair<ByteArray, Long> = RandomAccessFile(file, "r").use {
        fun read(start: Long) = ByteArray((it.length() - start).toInt()).also { bytes ->
            it.seek(start)
            it.readFully(bytes)
        }

        val start = (it.length() - TAIL_SIZE).coerceAtLeast(0)
        val tail = read(start)
        val directory = ApkDelta.directoryStart(tail) ?: start
        if (directory >= start) tail to start else read(directory) to directory
    }

    /** @param installed Used for everything that is the same, the result has to be verified
     * @throws IOException if the server does not support this */
    suspend fun download(target: File, installed: File?, progress: (Long, Long?) -> Unit) =
        withContext(Dispatchers.IO) {
            var length = 0L
            // GitHub does not support to ask for the last bytes without knowing the size
            requestBytes("0-0") { response ->
                directUrl = response.request.url.toString()
                length = response.header("Content-Range")?.substringAfter('/')?.toLongOrNull()
                    ?: throw UnsupportedRange()
            }
            var tailStart = (length - TAIL_SIZE).coerceAtLeast(0)
            var tail = requestBytes("$tailStart-${length - 1}")
            val directoryStart = ApkDelta.directoryStart(tail)
            if (directoryStart != null && directoryStart < tailStart) {
                tail = requestBytes("$directoryStart-${tailStart - 1}") + tail
                tailStart = length - tail.size
            }

            val new = ApkDelta.readDirectory(tail, tailStart)
            val old = installed?.let { file ->
                runCatching {
                    val (bytes, start) = readTail(file)
                    ApkDelta.readDirectory(bytes, start)
                }.getOrNull()
            }
            val pieces = if (new == null) listOf(ApkDelta.Piece(0, tailStart, null))
            else ApkDelta.plan(new, old, tailStart)

            RandomAccessFile(target, "rw").use { out ->
                out.setLength(length)
                out.seek(tailStart)
                out.write(tail)
                if (installed != null) copy(pieces, installed, out)
            }
            fetch(pieces.filter { it.oldStart == null }, target, tail.size.toLong(), progress)
        }

    private suspend fun copy(pieces: List<ApkDelta.Piece>, installed: File, out: RandomAccessFile) =
        RandomAccessFile(installed, "r").use { input ->
            for (piece in pieces) {
                currentCoroutineContext().ensureActive()
                var from = piece.oldStart ?: continue
                out.seek(piece.start)
                val end = from + piece.size
                while (from < end) {
                    val count = input.channel.transferTo(from, end - from, out.channel)
                    if (count <= 0) throw IOException("The installed file is too short")
                    from += count
                }
            }
        }

    private suspend fun fetch(
        pieces: List<ApkDelta.Piece>, target: File, done: Long, progress: (Long, Long?) -> Unit
    ) = coroutineScope {
        val chunks = ConcurrentLinkedQueue(pieces.flatMap { piece ->
            (piece.start until piece.end step CHUNK_SIZE).map {
                it to minOf(it + CHUNK_SIZE, piece.end)
            }
        })
        val total = done + pieces.sumOf { it.size }
        val loaded = AtomicLong(done)
        val lastProgress = AtomicLong(0)
        progress(done, total)

        repeat(minOf(CONNECTIONS, chunks.size)) {
            launch {
                RandomAccessFile(target, "rw").use { out ->
                    while (true) {
                        val (start, end) = chunks.poll() ?: break
                        fetchChunk(start, end, out) { count ->
                            val now = System.nanoTime()
                            val sum = loaded.addAndGet(count.toLong())
                            val last = lastProgress.get()
                            if (sum == total || (now - last > 100_000_000L &&
                                        lastProgress.compareAndSet(last, now))
                            ) progress(sum, total)
                        }
                    }
                }
            }
        }
    }

    private suspend fun fetchChunk(
        start: Long, end: Long, out: RandomAccessFile, onRead: (Int) -> Unit
    ) {
        var position = start
        var attempt = 0
        val buffer = ByteArray(BUFFER_SIZE)
        while (position < end) {
            try {
                request("$position-${end - 1}").use { response ->
                    val input = response.body.byteStream()
                    out.seek(position)
                    while (position < end) {
                        currentCoroutineContext().ensureActive()
                        val count = input.read(buffer, 0, minOf(BUFFER_SIZE.toLong(), end - position).toInt())
                        if (count < 0) throw IOException("The connection was closed")
                        out.write(buffer, 0, count)
                        position += count
                        attempt = 0
                        onRead(count)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: UnsupportedRange) {
                throw e
            } catch (e: IOException) {
                // Continues where it stopped
                currentCoroutineContext().ensureActive()
                retry(++attempt, e)
            }
        }
    }
}
