package com.lagradost.cloudstream3.ui.settings

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.random.Random

class ApkDeltaTest {
    private fun zip(vararg files: Pair<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            for ((name, data) in files) {
                zip.putNextEntry(ZipEntry(name).apply { time = 1_000_000_000_000 })
                zip.write(data)
            }
        }
        return out.toByteArray()
    }

    private fun bytes(seed: Int, size: Int = 100_000) = Random(seed).nextBytes(size)

    private fun directory(file: ByteArray) = ApkDelta.readDirectory(file, 0)!!

    @Test
    fun onlyChangedFilesAreDownloaded() {
        val old = zip("a" to bytes(1), "b" to bytes(2), "gone" to bytes(3), "c" to bytes(4), "z" to bytes(5))
        val new = zip("a" to bytes(1), "b" to bytes(9), "c" to bytes(4), "new" to bytes(8), "z" to bytes(5))
        val end = directory(new).start
        val pieces = ApkDelta.plan(directory(new), directory(old), end)

        // Put together it has to be the new file
        val result = ByteArray(end.toInt())
        var position = 0L
        for (piece in pieces) {
            assertEquals(position, piece.start)
            position = piece.end
            val source = if (piece.oldStart != null) old else new
            val from = (piece.oldStart ?: piece.start).toInt()
            source.copyInto(result, piece.start.toInt(), from, from + piece.size.toInt())
        }
        assertEquals(end, position)
        assertArrayEquals(new.copyOf(end.toInt()), result)

        val copied = pieces.filter { it.oldStart != null }.sumOf { it.size }
        assertTrue(copied in 200_000L..201_000L)
    }

    @Test
    fun withoutAnOldFileEverythingIsDownloaded() {
        val new = zip("a" to bytes(1), "b" to bytes(2))
        val end = directory(new).start
        assertEquals(
            listOf(ApkDelta.Piece(0, end, null)), ApkDelta.plan(directory(new), null, end)
        )
    }

    @Test
    fun theEndOfTheFileIsEnough() {
        val file = zip("a" to bytes(1), "b" to bytes(2))
        val start = ApkDelta.directoryStart(file.copyOfRange(file.size - 50, file.size))!!
        val tail = file.copyOfRange(start.toInt(), file.size)
        assertEquals(listOf("a", "b"), ApkDelta.readDirectory(tail, start)!!.entries.map { it.name })
        assertNull(ApkDelta.readDirectory(tail, start + 1))
        assertNull(ApkDelta.directoryStart(bytes(1)))
    }
}
