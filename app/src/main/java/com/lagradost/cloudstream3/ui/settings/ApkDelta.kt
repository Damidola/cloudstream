package com.lagradost.cloudstream3.ui.settings

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Most files inside of a new version are the same as in the installed one. This finds out which
 * parts of the new APK have to be downloaded by only reading the list of files at its end. */
object ApkDelta {
    class Entry(
        val name: String,
        /** Everything that says if the content is the same */
        val content: List<Int>,
        val offset: Long,
    )

    /** @param start Where the list of files begins */
    class Directory(val entries: List<Entry>, val start: Long)

    /** Bytes [start] until [end] of the new file
     * @param oldStart Where the same bytes are in the old file, null to download them */
    data class Piece(val start: Long, val end: Long, val oldStart: Long?) {
        val size: Long get() = end - start
    }

    private const val END_SIZE = 22
    private const val END_SIGNATURE = 0x06054b50
    private const val ENTRY_SIZE = 46
    private const val ENTRY_SIGNATURE = 0x02014b50

    /** One request is faster than copying less than this */
    private const val MIN_COPY = 32 * 1024L

    private fun ByteBuffer.unsignedInt(index: Int) = getInt(index).toLong() and 0xffffffffL
    private fun ByteBuffer.unsignedShort(index: Int) = getShort(index).toInt() and 0xffff

    private fun findEnd(buffer: ByteBuffer): Int? = (buffer.limit() - END_SIZE downTo 0)
        .firstOrNull {
            buffer.getInt(it) == END_SIGNATURE &&
                    it + END_SIZE + buffer.unsignedShort(it + 20) == buffer.limit()
        }

    /** @param tail The end of the file */
    fun directoryStart(tail: ByteArray): Long? {
        val buffer = ByteBuffer.wrap(tail).order(ByteOrder.LITTLE_ENDIAN)
        return findEnd(buffer)?.let { buffer.unsignedInt(it + 16) }
    }

    /** @param tail The end of the file, beginning at [tailStart] and with the entire list */
    fun readDirectory(tail: ByteArray, tailStart: Long): Directory? {
        val buffer = ByteBuffer.wrap(tail).order(ByteOrder.LITTLE_ENDIAN)
        val end = findEnd(buffer) ?: return null
        val start = buffer.unsignedInt(end + 16)
        if (start < tailStart) return null
        var position = (start - tailStart).toInt()
        val entries = ArrayList<Entry>()
        repeat(buffer.unsignedShort(end + 10)) {
            if (position + ENTRY_SIZE > end || buffer.getInt(position) != ENTRY_SIGNATURE) return null
            val nameSize = buffer.unsignedShort(position + 28)
            if (position + ENTRY_SIZE + nameSize > end) return null
            entries += Entry(
                String(tail, position + ENTRY_SIZE, nameSize),
                // Flags, method, time, date, checksum and both sizes
                listOf(
                    buffer.getInt(position + 8), buffer.getInt(position + 12),
                    buffer.getInt(position + 16), buffer.getInt(position + 20),
                    buffer.getInt(position + 24)
                ),
                buffer.unsignedInt(position + 42)
            )
            position += ENTRY_SIZE + nameSize +
                    buffer.unsignedShort(position + 30) + buffer.unsignedShort(position + 32)
        }
        return Directory(entries.sortedBy { it.offset }, start)
    }

    private class Region(val entry: Entry, val end: Long)

    /** Without the last one, as it also has the signature behind it */
    private fun regions(directory: Directory): List<Region> =
        directory.entries.zipWithNext { entry, next -> Region(entry, next.offset) }

    /** Everything before [end], in order and without gaps */
    fun plan(new: Directory, old: Directory?, end: Long): List<Piece> {
        val oldRegions = old?.let { regions(it) }.orEmpty().associateBy { it.entry.name }
        val pieces = ArrayList<Piece>()

        fun add(start: Long, stop: Long, oldStart: Long?) {
            if (start >= stop) return
            val last = pieces.lastOrNull()
            val isContinued = last != null && if (oldStart == null) last.oldStart == null
            else last.oldStart != null && last.oldStart + last.size == oldStart
            if (last != null && isContinued) pieces[pieces.lastIndex] = last.copy(end = stop)
            else pieces += Piece(start, stop, oldStart)
        }

        var position = 0L
        for (region in regions(new)) {
            val start = region.entry.offset
            if (region.end > end) break
            add(position, start, null)
            val same = oldRegions[region.entry.name]?.takeIf {
                it.entry.content == region.entry.content &&
                        it.end - it.entry.offset == region.end - start
            }
            add(start, region.end, same?.entry?.offset)
            position = region.end
        }
        add(position, end, null)

        val all = pieces.toList()
        pieces.clear()
        for (piece in all)
            add(piece.start, piece.end, piece.oldStart.takeIf { piece.size >= MIN_COPY })
        return pieces
    }
}
