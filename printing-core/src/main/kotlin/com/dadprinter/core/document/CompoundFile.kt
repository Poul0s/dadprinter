package com.dadprinter.core.document

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Thrown for documents that cannot be read without a password (shown as-is to the user). */
class PasswordProtectedDocumentException :
    UnsupportedOperationException(
        "Ce document est protégé par un mot de passe. Ouvrez-le dans son application, " +
            "puis enregistrez-le ou partagez-le en PDF pour l'imprimer."
    )

/**
 * Minimal read-only reader for the Microsoft Compound File Binary format (OLE2 / CFB, [MS-CFB]),
 * the container of legacy Office files (.doc, .xls, .ppt).
 * Only the streams directly under the root storage are exposed, which is all those formats need.
 */
class CompoundFile private constructor(private val data: ByteArray) {

    private val sectorSize: Int
    private val miniSectorSize: Int
    private val miniStreamCutoff: Int
    private val fat: IntArray
    private val miniFat: IntArray
    private val entries: List<DirEntry>
    private val miniStream: ByteArray

    private class DirEntry(
        val name: String,
        val type: Int,
        val left: Int,
        val right: Int,
        val child: Int,
        val startSector: Int,
        val size: Long
    )

    init {
        check(isCompoundFile(data)) { "Not a compound file" }
        val header = le(data)
        val sectorShift = header.getShort(0x1E).toInt() and 0xFFFF
        check(sectorShift == 9 || sectorShift == 12) { "Unsupported CFB sector size" }
        sectorSize = 1 shl sectorShift
        miniSectorSize = 1 shl (header.getShort(0x20).toInt() and 0xFFFF)
        miniStreamCutoff = header.getInt(0x38)
        val firstDirSector = header.getInt(0x30)
        val firstMiniFatSector = header.getInt(0x3C)
        val numMiniFatSectors = header.getInt(0x40)
        var difatSector = header.getInt(0x44)
        val numDifatSectors = header.getInt(0x48)

        // FAT sector list: 109 entries in the header, then the DIFAT chain
        val fatSectors = mutableListOf<Int>()
        for (i in 0 until 109) {
            val s = header.getInt(0x4C + i * 4)
            if (s >= 0) fatSectors.add(s)
        }
        var difatCount = 0
        val perDifat = sectorSize / 4 - 1
        while (difatSector >= 0 && difatCount < numDifatSectors && difatCount < MAX_SECTORS) {
            val off = sectorOffset(difatSector)
            val buf = le(data)
            for (i in 0 until perDifat) {
                val s = buf.getInt(off + i * 4)
                if (s >= 0) fatSectors.add(s)
            }
            difatSector = buf.getInt(off + perDifat * 4)
            difatCount++
        }

        val perSector = sectorSize / 4
        fat = IntArray(fatSectors.size * perSector)
        val buf = le(data)
        fatSectors.forEachIndexed { idx, s ->
            val off = sectorOffset(s)
            for (i in 0 until perSector) {
                fat[idx * perSector + i] = buf.getInt(off + i * 4)
            }
        }

        val miniFatBytes = if (numMiniFatSectors > 0 && firstMiniFatSector >= 0) {
            readChain(firstMiniFatSector, Long.MAX_VALUE)
        } else {
            ByteArray(0)
        }
        val miniFatBuf = le(miniFatBytes)
        miniFat = IntArray(miniFatBytes.size / 4) { miniFatBuf.getInt(it * 4) }

        val dirBytes = readChain(firstDirSector, Long.MAX_VALUE)
        val dirBuf = le(dirBytes)
        entries = (0 until dirBytes.size / 128).map { i ->
            val o = i * 128
            val nameLen = (dirBuf.getShort(o + 64).toInt() and 0xFFFF).coerceIn(0, 64)
            val name = String(dirBytes, o, (nameLen - 2).coerceAtLeast(0), Charsets.UTF_16LE)
            DirEntry(
                name = name,
                type = dirBytes[o + 66].toInt() and 0xFF,
                left = dirBuf.getInt(o + 68),
                right = dirBuf.getInt(o + 72),
                child = dirBuf.getInt(o + 76),
                startSector = dirBuf.getInt(o + 116),
                size = dirBuf.getInt(o + 120).toLong() and 0xFFFFFFFFL
            )
        }
        val root = entries.firstOrNull() ?: error("Empty CFB directory")
        miniStream = if (root.startSector >= 0 && root.size > 0) readChain(root.startSector, root.size) else ByteArray(0)
    }

    /** Names of the streams directly under the root storage. */
    val rootStreamNames: Set<String> by lazy { rootChildren().filter { it.type == TYPE_STREAM }.map { it.name }.toSet() }

    fun hasStream(name: String): Boolean = rootChildren().any { it.type == TYPE_STREAM && it.name.equals(name, true) }

    fun readStream(name: String): ByteArray? {
        val entry = rootChildren().firstOrNull { it.type == TYPE_STREAM && it.name.equals(name, ignoreCase = true) }
            ?: return null
        check(entry.size <= MAX_STREAM_BYTES) { "Stream too large" }
        if (entry.size == 0L) return ByteArray(0)
        return if (entry.size < miniStreamCutoff) readMiniChain(entry.startSector, entry.size)
        else readChain(entry.startSector, entry.size)
    }

    private fun rootChildren(): List<DirEntry> {
        val result = mutableListOf<DirEntry>()
        val visited = HashSet<Int>()
        fun walk(id: Int) {
            if (id < 0 || id >= entries.size || !visited.add(id)) return
            val e = entries[id]
            walk(e.left)
            result.add(e)
            walk(e.right)
        }
        walk(entries[0].child)
        return result
    }

    private fun sectorOffset(sector: Int): Int {
        val off = (sector.toLong() + 1) * sectorSize
        check(off < data.size) { "Sector out of file" }
        return off.toInt()
    }

    private fun readChain(start: Int, size: Long): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        var sector = start
        var count = 0
        while (sector >= 0 && out.size() < size) {
            check(count++ < MAX_SECTORS) { "Corrupted FAT chain" }
            val off = sectorOffset(sector)
            val len = minOf(sectorSize, data.size - off, (size - out.size()).coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
            out.write(data, off, len)
            sector = if (sector < fat.size) fat[sector] else END_OF_CHAIN
        }
        return out.toByteArray()
    }

    private fun readMiniChain(start: Int, size: Long): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        var sector = start
        var count = 0
        while (sector >= 0 && out.size() < size) {
            check(count++ < MAX_SECTORS && sector < miniFat.size) { "Corrupted mini FAT chain" }
            val off = sector * miniSectorSize
            check(off < miniStream.size) { "Mini sector out of stream" }
            val len = minOf(miniSectorSize, miniStream.size - off, (size - out.size()).toInt())
            out.write(miniStream, off, len)
            sector = miniFat[sector]
        }
        return out.toByteArray()
    }

    companion object {
        private const val TYPE_STREAM = 2
        private const val END_OF_CHAIN = -2
        private const val MAX_SECTORS = 1 shl 20
        private const val MAX_STREAM_BYTES = 128L * 1024 * 1024
        private val SIGNATURE = byteArrayOf(
            0xD0.toByte(), 0xCF.toByte(), 0x11, 0xE0.toByte(), 0xA1.toByte(), 0xB1.toByte(), 0x1A, 0xE1.toByte()
        )

        fun isCompoundFile(bytes: ByteArray): Boolean =
            bytes.size >= 512 && SIGNATURE.indices.all { bytes[it] == SIGNATURE[it] }

        fun open(bytes: ByteArray): CompoundFile = CompoundFile(bytes)

        internal fun le(bytes: ByteArray): ByteBuffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    }
}
