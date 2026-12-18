package com.hawkyss.uniplayerplus.core

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

/**
 * Extrae y guarda automáticamente el ícono/imagen de un juego Unity/Windows en filesDir/game_icons/.
 * Prioridad:
 * 1. Imágenes comunes en la carpeta del juego o subcarpeta *_Data (icon.png, logo.png, cover.png, etc.).
 * 2. Archivos .ico en la carpeta del juego o subcarpeta *_Data.
 * 3. Recurso RT_ICON embebido dentro del ejecutable .exe (PE32 / PE32+).
 */
object GameIconExtractor {

    private const val MAX_IMAGE_BYTES = 10 * 1024 * 1024L // 10 MB
    private const val MAX_ICON_SIZE = 512 * 1024 // 512 KB por recurso RT_ICON
    private const val RT_ICON = 3

    private val PNG_SIGNATURE = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A
    )

    private val COMMON_IMAGE_NAMES = listOf(
        "icon.png", "logo.png", "cover.png", "banner.png",
        "icon.jpg", "icon.jpeg", "logo.jpg", "cover.jpg", "banner.jpg",
        "icon.webp", "cover.webp"
    )

    private val COMMON_ICO_NAMES = listOf(
        "icon.ico", "app.ico", "game.ico"
    )

    suspend fun extractAndSaveIcon(
        context: Context,
        executablePath: String,
        folderPath: String
    ): String? = withContext(Dispatchers.IO) {
        val exeFile = executablePath.takeIf { it.isNotBlank() && !it.startsWith("content://") }
            ?.let { File(it) }
            ?.takeIf { it.exists() && it.isFile }

        val dir = folderPath.takeIf { it.isNotBlank() && !it.startsWith("content://") }
            ?.let { File(it) }
            ?.takeIf { it.exists() && it.isDirectory }
            ?: exeFile?.parentFile?.takeIf { it.exists() && it.isDirectory }

        val bitmap = findBitmapInFolder(dir)
            ?: exeFile?.let { extractBitmapFromExe(it) }
            ?: return@withContext null

        saveBitmapToInternalStorage(context, bitmap)
    }

    private fun findBitmapInFolder(folder: File?): Bitmap? {
        if (folder == null || !folder.isDirectory) return null

        val candidateDirs = buildList {
            add(folder)
            folder.listFiles { f -> f.isDirectory && f.name.endsWith("_Data", ignoreCase = true) }
                ?.forEach { add(it) }
        }

        // 1) Imágenes directas (.png/.jpg/.webp)
        for (dir in candidateDirs) {
            val files = dir.listFiles { f -> f.isFile && f.length() in 1..MAX_IMAGE_BYTES } ?: continue
            for (targetName in COMMON_IMAGE_NAMES) {
                val match = files.firstOrNull { it.name.equals(targetName, ignoreCase = true) }
                if (match != null) {
                    decodeSafeBitmap(match)?.let { return it }
                }
            }
        }

        // 2) Archivos .ico
        for (dir in candidateDirs) {
            val files = dir.listFiles { f ->
                f.isFile && f.extension.equals("ico", ignoreCase = true) && f.length() in 22..MAX_IMAGE_BYTES
            } ?: continue

            val ordered = files.sortedBy { file ->
                val idx = COMMON_ICO_NAMES.indexOfFirst { it.equals(file.name, ignoreCase = true) }
                if (idx >= 0) idx else COMMON_ICO_NAMES.size
            }
            for (icoFile in ordered) {
                decodeIcoFile(icoFile)?.let { return it }
            }
        }

        return null
    }

    private fun decodeSafeBitmap(file: File): Bitmap? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

            val maxDim = maxOf(bounds.outWidth, bounds.outHeight)
            var sampleSize = 1
            while (maxDim / sampleSize > 512) {
                sampleSize *= 2
            }

            val opts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
            BitmapFactory.decodeFile(file.absolutePath, opts)
        } catch (_: Exception) {
            null
        }
    }

    private fun decodeIcoFile(file: File): Bitmap? {
        return try {
            val bytes = file.readBytes()
            if (bytes.size < 6) return null
            val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val reserved = buf.getShort(0).toInt() and 0xFFFF
            val type = buf.getShort(2).toInt() and 0xFFFF
            val count = buf.getShort(4).toInt() and 0xFFFF
            if (reserved != 0 || type != 1 || count <= 0 || bytes.size < 6 + count * 16) return null

            var bestOffset = -1
            var bestSize = -1
            var bestScore = -1

            for (i in 0 until count) {
                val entryOffset = 6 + i * 16
                val wRaw = bytes[entryOffset].toInt() and 0xFF
                val hRaw = bytes[entryOffset + 1].toInt() and 0xFF
                val w = if (wRaw == 0) 256 else wRaw
                val h = if (hRaw == 0) 256 else hRaw
                val bpp = buf.getShort(entryOffset + 6).toInt() and 0xFFFF
                val imgSize = buf.getInt(entryOffset + 8)
                val imgOffset = buf.getInt(entryOffset + 12)

                if (imgOffset <= 0 || imgSize <= 0 || imgOffset.toLong() + imgSize.toLong() > bytes.size) continue
                val score = w * h * maxOf(bpp, 8)
                if (score > bestScore) {
                    bestScore = score
                    bestOffset = imgOffset
                    bestSize = imgSize
                }
            }

            if (bestOffset < 0 || bestSize <= 0) return null
            val entryBytes = bytes.copyOfRange(bestOffset, bestOffset + bestSize)
            decodeIconPayload(entryBytes)
        } catch (_: Exception) {
            null
        }
    }

    private fun extractBitmapFromExe(exeFile: File): Bitmap? {
        return try {
            RandomAccessFile(exeFile, "r").use { raf ->
                if (raf.length() < 64) return null

                // DOS header: "MZ"
                if (raf.readByte().toInt() != 'M'.code || raf.readByte().toInt() != 'Z'.code) {
                    return null
                }

                val eLfanew = readUInt32LE(raf, 0x3C)
                if (eLfanew <= 0 || eLfanew + 24 >= raf.length()) return null

                // PE signature: "PE\0\0"
                raf.seek(eLfanew)
                val sig = ByteArray(4)
                raf.readFully(sig)
                if (sig[0] != 'P'.code.toByte() || sig[1] != 'E'.code.toByte() || sig[2] != 0.toByte() || sig[3] != 0.toByte()) {
                    return null
                }

                val coffOffset = eLfanew + 4
                val numberOfSections = readUInt16LE(raf, coffOffset + 2)
                val sizeOfOptionalHeader = readUInt16LE(raf, coffOffset + 16)
                if (numberOfSections <= 0 || numberOfSections > 96 || sizeOfOptionalHeader < 96) return null

                val optOffset = coffOffset + 20
                val magic = readUInt16LE(raf, optOffset)
                // Resource Table DataDirectory es el índice 2 (offset 96+16 para PE32, 112+16 para PE32+)
                val resourceDirEntryOffset = when (magic) {
                    0x010B -> optOffset + 96 + 16 // PE32
                    0x020B -> optOffset + 112 + 16 // PE32+
                    else -> return null
                }
                if (resourceDirEntryOffset + 8 > optOffset + sizeOfOptionalHeader) return null

                val rsrcRva = readUInt32LE(raf, resourceDirEntryOffset)
                val rsrcSize = readUInt32LE(raf, resourceDirEntryOffset + 4)
                if (rsrcRva <= 0 || rsrcSize <= 0) return null

                // Leer tabla de secciones para traducir RVA -> file offset
                val sectionsOffset = optOffset + sizeOfOptionalHeader
                val sections = ArrayList<PeSection>(numberOfSections)
                for (i in 0 until numberOfSections) {
                    val sOff = sectionsOffset + i * 40L
                    if (sOff + 40 > raf.length()) break
                    val virtualSize = readUInt32LE(raf, sOff + 8)
                    val virtualAddress = readUInt32LE(raf, sOff + 12)
                    val sizeOfRawData = readUInt32LE(raf, sOff + 16)
                    val pointerToRawData = readUInt32LE(raf, sOff + 20)
                    sections.add(PeSection(virtualAddress, maxOf(virtualSize, sizeOfRawData), pointerToRawData))
                }

                fun rvaToFileOffset(rva: Long): Long? {
                    for (s in sections) {
                        if (rva >= s.virtualAddress && rva < s.virtualAddress + s.span) {
                            return s.rawOffset + (rva - s.virtualAddress)
                        }
                    }
                    return null
                }

                val rsrcFileOffset = rvaToFileOffset(rsrcRva) ?: return null
                val iconDataEntries = collectIconEntries(raf, rsrcFileOffset)
                if (iconDataEntries.isEmpty()) return null

                // Ordenar de mayor tamaño a menor para elegir el ícono de mejor resolución
                val sorted = iconDataEntries
                    .filter { it.size in 16..MAX_ICON_SIZE }
                    .sortedByDescending { it.size }

                for (entry in sorted) {
                    val dataFileOffset = rvaToFileOffset(entry.rva) ?: continue
                    if (dataFileOffset <= 0 || dataFileOffset + entry.size > raf.length()) continue
                    val payload = ByteArray(entry.size)
                    raf.seek(dataFileOffset)
                    raf.readFully(payload)
                    decodeIconPayload(payload)?.let { return it }
                }

                null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun collectIconEntries(raf: RandomAccessFile, rsrcBase: Long): List<ResourceDataRef> {
        val result = mutableListOf<ResourceDataRef>()
        // Nivel 1: Tipo (buscamos RT_ICON = 3)
        val typeEntries = readDirectoryEntries(raf, rsrcBase)
        val iconTypeDir = typeEntries.firstOrNull { !it.isName && it.id == RT_ICON && it.isSubdir }
            ?: return emptyList()

        // Nivel 2: IDs de íconos
        val idEntries = readDirectoryEntries(raf, rsrcBase + iconTypeDir.offset)
        for (idEntry in idEntries) {
            if (!idEntry.isSubdir) continue
            // Nivel 3: Idiomas
            val langEntries = readDirectoryEntries(raf, rsrcBase + idEntry.offset)
            for (langEntry in langEntries) {
                if (langEntry.isSubdir) continue
                val dataEntryOffset = rsrcBase + langEntry.offset
                if (dataEntryOffset + 16 > raf.length()) continue
                val dataRva = readUInt32LE(raf, dataEntryOffset)
                val dataSize = readUInt32LE(raf, dataEntryOffset + 4).toInt()
                if (dataRva > 0 && dataSize > 0) {
                    result.add(ResourceDataRef(dataRva, dataSize))
                }
            }
        }
        return result
    }

    private fun readDirectoryEntries(raf: RandomAccessFile, dirOffset: Long): List<ResourceDirEntry> {
        if (dirOffset <= 0 || dirOffset + 16 > raf.length()) return emptyList()
        val namedCount = readUInt16LE(raf, dirOffset + 12)
        val idCount = readUInt16LE(raf, dirOffset + 14)
        val total = (namedCount + idCount).coerceAtMost(256)
        val entries = ArrayList<ResourceDirEntry>(total)
        val entriesStart = dirOffset + 16
        for (i in 0 until total) {
            val eOff = entriesStart + i * 8L
            if (eOff + 8 > raf.length()) break
            val nameOrId = readUInt32LE(raf, eOff)
            val offsetToData = readUInt32LE(raf, eOff + 4)
            val isName = (nameOrId and 0x80000000L) != 0L
            val isSubdir = (offsetToData and 0x80000000L) != 0L
            entries.add(
                ResourceDirEntry(
                    isName = isName,
                    id = (nameOrId and 0x7FFFFFFFL).toInt(),
                    isSubdir = isSubdir,
                    offset = offsetToData and 0x7FFFFFFFL
                )
            )
        }
        return entries
    }

    private fun decodeIconPayload(payload: ByteArray): Bitmap? {
        if (payload.size < 16) return null
        // Caso 1: PNG embebido (común en íconos de 256x256 en Unity)
        if (isPng(payload)) {
            return BitmapFactory.decodeByteArray(payload, 0, payload.size)
        }
        // Caso 2: DIB (BITMAPINFOHEADER) de 32-bit BGRA o 24-bit BGR
        return decodeDibToBitmap(payload)
    }

    private fun isPng(bytes: ByteArray): Boolean {
        if (bytes.size < PNG_SIGNATURE.size) return false
        for (i in PNG_SIGNATURE.indices) {
            if (bytes[i] != PNG_SIGNATURE[i]) return false
        }
        return true
    }

    private fun decodeDibToBitmap(dib: ByteArray): Bitmap? {
        return try {
            val buf = ByteBuffer.wrap(dib).order(ByteOrder.LITTLE_ENDIAN)
            val headerSize = buf.getInt(0)
            if (headerSize < 40 || headerSize >= dib.size) return null

            val width = buf.getInt(4)
            val heightDouble = buf.getInt(8) // en ICO DIB es height * 2 (XOR + AND mask)
            val height = kotlin.math.abs(heightDouble) / 2
            val bitCount = buf.getShort(14).toInt() and 0xFFFF
            val compression = buf.getInt(16)

            if (width <= 0 || height <= 0 || width > 512 || height > 512) return null
            if (compression != 0) return null // solo sin comprimir (BI_RGB)

            if (bitCount == 32) {
                val pixelDataOffset = headerSize
                val needed = width * height * 4
                if (pixelDataOffset + needed > dib.size) return null
                val pixels = IntArray(width * height)
                var hasAnyAlpha = false
                for (y in 0 until height) {
                    val srcRow = height - 1 - y
                    for (x in 0 until width) {
                        val idx = pixelDataOffset + (srcRow * width + x) * 4
                        val b = dib[idx].toInt() and 0xFF
                        val g = dib[idx + 1].toInt() and 0xFF
                        val r = dib[idx + 2].toInt() and 0xFF
                        val a = dib[idx + 3].toInt() and 0xFF
                        if (a > 0) hasAnyAlpha = true
                        pixels[y * width + x] = (a shl 24) or (r shl 16) or (g shl 8) or b
                    }
                }
                if (!hasAnyAlpha) {
                    for (i in pixels.indices) {
                        pixels[i] = pixels[i] or 0xFF000000.toInt()
                    }
                }
                Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
            } else if (bitCount == 24) {
                val rowStride = ((width * 3 + 3) / 4) * 4
                val pixelDataOffset = headerSize
                if (pixelDataOffset + rowStride * height > dib.size) return null
                val pixels = IntArray(width * height)
                for (y in 0 until height) {
                    val srcRow = height - 1 - y
                    val rowStart = pixelDataOffset + srcRow * rowStride
                    for (x in 0 until width) {
                        val idx = rowStart + x * 3
                        val b = dib[idx].toInt() and 0xFF
                        val g = dib[idx + 1].toInt() and 0xFF
                        val r = dib[idx + 2].toInt() and 0xFF
                        pixels[y * width + x] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                    }
                }
                Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
            } else {
                null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun saveBitmapToInternalStorage(context: Context, bitmap: Bitmap): String? {
        return try {
            val iconsDir = File(context.filesDir, "game_icons").apply { mkdirs() }
            val targetFile = File(iconsDir, "auto_${UUID.randomUUID()}.png")
            targetFile.outputStream().use { out ->
                if (!bitmap.compress(Bitmap.CompressFormat.PNG, 95, out)) {
                    targetFile.delete()
                    return null
                }
            }
            targetFile.absolutePath
        } catch (_: Exception) {
            null
        }
    }

    private fun readUInt16LE(raf: RandomAccessFile, offset: Long): Int {
        raf.seek(offset)
        val b0 = raf.readUnsignedByte()
        val b1 = raf.readUnsignedByte()
        return b0 or (b1 shl 8)
    }

    private fun readUInt32LE(raf: RandomAccessFile, offset: Long): Long {
        raf.seek(offset)
        val b0 = raf.readUnsignedByte().toLong()
        val b1 = raf.readUnsignedByte().toLong()
        val b2 = raf.readUnsignedByte().toLong()
        val b3 = raf.readUnsignedByte().toLong()
        return b0 or (b1 shl 8) or (b2 shl 16) or (b3 shl 24)
    }

    private data class PeSection(
        val virtualAddress: Long,
        val span: Long,
        val rawOffset: Long
    )

    private data class ResourceDirEntry(
        val isName: Boolean,
        val id: Int,
        val isSubdir: Boolean,
        val offset: Long
    )

    private data class ResourceDataRef(
        val rva: Long,
        val size: Int
    )
}
