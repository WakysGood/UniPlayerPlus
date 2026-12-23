package com.hawkyss.uniplayerplus.runtime

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.system.Os
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.github.luben.zstd.ZstdInputStream
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.json.JSONArray
import org.json.JSONObject
import org.tukaani.xz.XZInputStream
import java.io.BufferedInputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.util.UUID
import java.util.zip.GZIPInputStream
import java.util.zip.ZipInputStream

class RuntimeManager(private val context: Context) {

    private val baseDir: File
        get() = File(context.filesDir, "runtimes").apply { mkdirs() }

    val rootfsDir: File
        get() = File(File(context.filesDir, "container"), "rootfs").apply { mkdirs() }

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun folderFor(type: RuntimeType): File {
        return File(baseDir, type.folderName).apply { mkdirs() }
    }

    data class ExtractStats(
        val files: Int = 0,
        val symlinks: Int = 0,
        val hardlinks: Int = 0,
        val directories: Int = 0,
        val skippedErrors: Int = 0
    ) {
        fun plus(other: ExtractStats): ExtractStats = ExtractStats(
            files = files + other.files,
            symlinks = symlinks + other.symlinks,
            hardlinks = hardlinks + other.hardlinks,
            directories = directories + other.directories,
            skippedErrors = skippedErrors + other.skippedErrors
        )

        fun summary(): String = "$files archivos, $symlinks symlinks, $skippedErrors errores omitidos"
    }

    fun isRootfsInstalled(): Boolean {
        val dir = File(File(context.filesDir, "container"), "rootfs")
        return dir.exists() && (dir.listFiles()?.isNotEmpty() == true)
    }

    fun isValidRootfsStructure(root: File = File(File(context.filesDir, "container"), "rootfs")): Boolean {
        if (!root.exists()) return false
        val effective = resolveEffectiveRootfsDir(root)
        val hasLib = File(effective, "lib").let { it.isDirectory && it.listFiles()?.isNotEmpty() == true }
        val hasUsrLib = File(effective, "usr/lib").let { it.isDirectory && it.listFiles()?.isNotEmpty() == true }
        val hasLocale = File(effective, "bin/locale").exists() ||
            File(effective, "usr/bin/locale").exists() ||
            File(effective, "usr/bin/localedef").exists() ||
            File(effective, "bin/localedef").exists()
        val hasShell = findContainerShell(effective) != null
        return hasLib || hasUsrLib || hasLocale || hasShell
    }

    fun findContainerShell(root: File = File(File(context.filesDir, "container"), "rootfs")): String? {
        val effective = resolveEffectiveRootfsDir(root)
        val candidates = listOf("/bin/sh", "/usr/bin/sh", "/bin/bash", "/usr/bin/bash")
        return candidates.firstOrNull { rel ->
            val f = File(effective, rel.removePrefix("/"))
            f.exists() || isSymlink(f)
        }
    }

    fun hasValidRootfsShell(): Boolean = findContainerShell() != null

    fun describeRootfsShellDiagnostics(): String {
        val dir = File(File(context.filesDir, "container"), "rootfs")
        val effective = resolveEffectiveRootfsDir(dir)
        val binEntries = File(effective, "bin").listFiles()?.map { it.name }?.sorted()?.take(25)
        val usrBinEntries = File(effective, "usr/bin").listFiles()?.map { it.name }?.sorted()?.take(25)
        val binText = binEntries?.joinToString(", ")?.ifBlank { "(vacío)" } ?: "(no existe)"
        val usrBinText = usrBinEntries?.joinToString(", ")?.ifBlank { "(vacío)" } ?: "(no existe)"
        return "/bin=[$binText] | /usr/bin=[$usrBinText]"
    }

    private fun resolveEffectiveRootfsDir(base: File): File {
        if (File(base, "bin").exists() || File(base, "usr/bin").exists()) return base
        val children = base.listFiles()?.filter { it.isDirectory } ?: return base
        return if (children.size == 1 && (File(children[0], "bin").exists() || File(children[0], "usr/bin").exists())) {
            children[0]
        } else {
            base
        }
    }

    fun getRootfsSizeMb(): Float {
        val dir = File(File(context.filesDir, "container"), "rootfs")
        return calculateSizeMb(dir)
    }

    fun deleteRootfs(): Boolean {
        val dir = File(File(context.filesDir, "container"), "rootfs")
        if (!dir.exists()) return false
        val deleted = dir.deleteRecursively()
        dir.mkdirs()
        return deleted
    }

    /**
     * Comprueba si los archivos base de Winlator están empaquetados en assets/winlator/.
     */
    fun hasBundledBaseContainer(): Boolean {
        return try {
            context.assets.list(BUNDLED_WINLATOR_DIR)?.contains("rootfs.tzst") == true
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Extrae rootfs.tzst y rootfs_patches.tzst (si existe) desde assets/winlator/
     * hacia filesDir/container/rootfs. También extrae container_pattern.tzst y pulseaudio.tzst
     * en filesDir/container/ si están presentes.
     */
    suspend fun installBundledBaseContainer(
        onStatus: (String) -> Unit = {}
    ): Result<Float> = reinstallEmbeddedContainer(onStatus).map { it.first }

    /**
     * Si el prefijo Wine aún no tiene drive_c, extrae container_pattern.tzst en prefixDir
     * y aplana la carpeta .wine/ si viene envuelta.
     */
    fun installContainerPatternIfNeeded(
        prefixDir: File,
        onStatus: (String) -> Unit = {}
    ) {
        val driveC = File(prefixDir, "drive_c")
        val kernel32 = File(prefixDir, "drive_c/windows/system32/kernel32.dll")
        val timestampFile = File(prefixDir, ".update-timestamp")
        if (driveC.isDirectory) {
            // Si una ejecución anterior de wineboot se interrumpió, system32 queda sin kernel32.dll
            // pero .update-timestamp impide que Wine vuelva a poblar el prefijo.
            if (!kernel32.exists() && timestampFile.isFile) {
                if (timestampFile.delete()) {
                    onStatus("WARN: Prefijo incompleto (falta kernel32.dll); regenerando con wineboot...")
                }
            }
            return
        }
        if (!assetExists("$BUNDLED_WINLATOR_DIR/container_pattern.tzst")) return

        val tempPattern = File(context.cacheDir, "bundled_container_pattern.tzst")
        try {
            onStatus("Inicializando prefijo Wine (container_pattern.tzst)...")
            prefixDir.mkdirs()
            copyAssetToFile("$BUNDLED_WINLATOR_DIR/container_pattern.tzst", tempPattern)
            extractArchiveInto(tempPattern, prefixDir, prefixDir.canonicalPath)

            val nestedWine = File(prefixDir, ".wine")
            if (nestedWine.isDirectory) {
                nestedWine.listFiles()?.forEach { child ->
                    val dest = File(prefixDir, child.name)
                    if (!dest.exists()) {
                        child.renameTo(dest)
                    }
                }
                if (nestedWine.listFiles().isNullOrEmpty()) {
                    nestedWine.delete()
                }
            }
            // Si container_pattern.tzst incluye .update-timestamp pero falta kernel32.dll,
            // eliminarlo para que wineboot genere los enlaces/DLLs de system32 en el primer inicio.
            if (timestampFile.isFile && !kernel32.exists()) {
                timestampFile.delete()
            }
        } catch (_: Exception) {
            // Si falla, Wine creará el prefijo desde cero
        } finally {
            tempPattern.takeIf { it.exists() }?.delete()
        }
    }

    /**
     * Crea /etc/hosts en el rootfs si falta. Sin él, glibc resuelve "localhost" (hostname de Android)
     * vía DNS y Wine/Unity esperan timeouts de ~10 s en cada getaddrinfo durante el arranque.
     */
    fun ensureContainerNetworkConfig(rootfsDir: File, onLog: (String) -> Unit = {}) {
        runCatching {
            val etc = File(rootfsDir, "etc").apply { mkdirs() }
            val hosts = File(etc, "hosts")
            if (!hosts.isFile || !hosts.readText().contains("localhost")) {
                hosts.writeText(
                    "127.0.0.1 localhost localhost.localdomain\n" +
                        "::1 localhost ip6-localhost ip6-loopback\n"
                )
                onLog("Red del contenedor: /etc/hosts creado (evita timeouts DNS al iniciar).")
            }
            val hostname = File(etc, "hostname")
            if (!hostname.isFile) hostname.writeText("localhost\n")
        }.onFailure { onLog("WARN: No se pudo escribir /etc/hosts: ${it.message}") }
    }

    /**
     * Parches binarios de compatibilidad sobre DLLs builtin de Wine.
     *
     * iphlpapi.dll!GetAdaptersAddresses corrompe su lista de adaptadores bajo PRoot/Android y
     * crashea en free_adapters (Unity IL2CPP la llama tras cargar la primera escena). Se fuerza a
     * devolver ERROR_NO_DATA (sin adaptadores), igual que un equipo sin red.
     */
    fun applyWineCompatPatches(rootfsDir: File, prefixDir: File, onLog: (String) -> Unit = {}) {
        val targets = listOf(
            File(rootfsDir, "opt/wine/lib/wine/x86_64-windows/iphlpapi.dll"),
            File(prefixDir, "drive_c/windows/system32/iphlpapi.dll")
        )
        targets.forEach { dll ->
            val result = runCatching { patchExportToReturn(dll, "GetAdaptersAddresses", ERROR_NO_DATA) }
                .getOrElse { PatchResult.FAILED }
            if (result == PatchResult.PATCHED) {
                onLog("Parche Wine aplicado: ${dll.name}!GetAdaptersAddresses -> ERROR_NO_DATA")
            }
        }
    }

    private enum class PatchResult { PATCHED, ALREADY, SKIPPED, FAILED }

    private fun patchExportToReturn(dll: File, exportName: String, returnValue: Int): PatchResult {
        if (!dll.isFile) return PatchResult.SKIPPED
        val data = dll.readBytes()
        val offset = findPeExportFileOffset(data, exportName) ?: return PatchResult.SKIPPED
        if (offset + 8 > data.size) return PatchResult.SKIPPED
        // mov eax, imm32 ; ret
        val patch = byteArrayOf(
            0xB8.toByte(),
            (returnValue and 0xFF).toByte(),
            ((returnValue shr 8) and 0xFF).toByte(),
            ((returnValue shr 16) and 0xFF).toByte(),
            ((returnValue shr 24) and 0xFF).toByte(),
            0xC3.toByte()
        )
        if ((patch.indices).all { data[offset + it] == patch[it] }) return PatchResult.ALREADY
        // Prólogo hotpatch x86_64 de Wine: lea 0x0(%rsp),%rsp
        val hotpatch = byteArrayOf(0x48, 0x8D.toByte(), 0xA4.toByte(), 0x24, 0, 0, 0, 0)
        if (!(hotpatch.indices).all { data[offset + it] == hotpatch[it] }) return PatchResult.SKIPPED
        java.io.RandomAccessFile(dll, "rw").use { raf ->
            raf.seek(offset.toLong())
            raf.write(patch)
        }
        return PatchResult.PATCHED
    }

    private fun findPeExportFileOffset(data: ByteArray, exportName: String): Int? {
        val bb = java.nio.ByteBuffer.wrap(data).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        if (data.size < 0x40 || bb.getShort(0).toInt() != 0x5A4D) return null
        val pe = bb.getInt(0x3C)
        if (pe <= 0 || pe + 24 > data.size || bb.getInt(pe) != 0x00004550) return null
        val numSections = bb.getShort(pe + 6).toInt() and 0xFFFF
        val optSize = bb.getShort(pe + 20).toInt() and 0xFFFF
        val opt = pe + 24
        val magic = bb.getShort(opt).toInt() and 0xFFFF
        val dataDirOffset = if (magic == 0x20B) opt + 112 else opt + 96
        val exportRva = bb.getInt(dataDirOffset)
        if (exportRva == 0) return null
        val secTable = opt + optSize
        fun rvaToOffset(rva: Int): Int? {
            for (i in 0 until numSections) {
                val s = secTable + i * 40
                val vsize = bb.getInt(s + 8)
                val va = bb.getInt(s + 12)
                val rsize = bb.getInt(s + 16)
                val raw = bb.getInt(s + 20)
                if (rva >= va && rva < va + maxOf(vsize, rsize)) return raw + (rva - va)
            }
            return null
        }
        val exp = rvaToOffset(exportRva) ?: return null
        val numNames = bb.getInt(exp + 24)
        val funcs = rvaToOffset(bb.getInt(exp + 28)) ?: return null
        val names = rvaToOffset(bb.getInt(exp + 32)) ?: return null
        val ords = rvaToOffset(bb.getInt(exp + 36)) ?: return null
        val target = exportName.toByteArray(Charsets.US_ASCII)
        for (i in 0 until numNames) {
            val nameOff = rvaToOffset(bb.getInt(names + i * 4)) ?: continue
            if (nameOff + target.size >= data.size) continue
            var match = data[nameOff + target.size] == 0.toByte()
            var j = 0
            while (match && j < target.size) {
                if (data[nameOff + j] != target[j]) match = false
                j++
            }
            if (!match) continue
            val ord = bb.getShort(ords + i * 2).toInt() and 0xFFFF
            val funcRva = bb.getInt(funcs + ord * 4)
            return rvaToOffset(funcRva)
        }
        return null
    }

    /**
     * Configura las unidades dosdevices (c:, d: -> /mnt/game, z: -> /) y desactiva
     * Managed/Decorated en user.reg para que winex11.drv mapee ventanas de inmediato
     * sin esperar a un Window Manager externo.
     */
    fun ensurePrefixDrivesAndX11Config(
        prefixDir: File,
        onLog: (String) -> Unit = {}
    ) {
        val dosDevicesDir = File(prefixDir, "dosdevices").apply { mkdirs() }
        val driveTargets = linkedMapOf(
            "c:" to "../drive_c",
            "d:" to "/mnt/game",
            "z:" to "/"
        )
        driveTargets.forEach { (drive, target) ->
            val linkFile = File(dosDevicesDir, drive)
            runCatching { Os.remove(linkFile.absolutePath) }
            runCatching { linkFile.delete() }
            try {
                Os.symlink(target, linkFile.absolutePath)
            } catch (e: Exception) {
                onLog("WARN: No se pudo crear enlace $drive -> $target: ${e.message}")
            }
        }
        onLog("Unidades Wine listas: C:=../drive_c, D:=/mnt/game, Z:=/")

        // Asegurar Managed=N y Decorated=N en user.reg para mapeo directo en EmbeddedX11Server,
        // y fijar Audio=pulse en [Software\\Wine\\Drivers] para usar el servidor PulseAudio (AAudio)
        // y evitar que Wine haga fallback a winealsa.drv (que crashea mmdevapi sin android_aserver).
        val userReg = File(prefixDir, "user.reg")
        if (userReg.isFile) {
            runCatching {
                var content = userReg.readText()
                var changed = false
                if (!content.contains("[Software\\\\Wine\\\\X11 Driver]", ignoreCase = true)) {
                    content += "\n[Software\\\\Wine\\\\X11 Driver]\n" +
                        "\"Managed\"=\"N\"\n" +
                        "\"Decorated\"=\"N\"\n" +
                        "\"GrabFullscreen\"=\"N\"\n" +
                        "\"UseTakeFocus\"=\"N\"\n"
                    changed = true
                    onLog("Registro Wine actualizado: X11 Driver Managed=N, Decorated=N")
                }
                val driversHeader = "[Software\\\\Wine\\\\Drivers]"
                val driversRegex = Regex(
                    """(?i)(\[Software\\\\Wine\\\\Drivers\][^\n]*\n)([^\[]*)"""
                )
                val match = driversRegex.find(content)
                if (match == null) {
                    content += "\n$driversHeader\n\"Audio\"=\"pulse\"\n"
                    changed = true
                    onLog("Registro Wine actualizado: Drivers Audio=pulse")
                } else {
                    val sectionBody = match.groupValues[2]
                    val audioLineRegex = Regex("""(?im)^"Audio"="[^"]*"\r?$""")
                    val newBody = if (audioLineRegex.containsMatchIn(sectionBody)) {
                        audioLineRegex.replace(sectionBody, "\"Audio\"=\"pulse\"")
                    } else {
                        "\"Audio\"=\"pulse\"\n$sectionBody"
                    }
                    if (newBody != sectionBody) {
                        content = content.replaceRange(
                            match.range,
                            match.groupValues[1] + newBody
                        )
                        changed = true
                        onLog("Registro Wine actualizado: Drivers Audio=pulse")
                    }
                }
                if (changed) {
                    userReg.writeText(content)
                }
            }
        }
    }

    /**
     * Limpia únicamente filesDir/container/rootfs y re-extrae en orden estricto:
     * 1) rootfs.tzst completo
     * 2) rootfs_patches.tzst encima (sin limpiar la carpeta)
     * 3) pulseaudio.tzst en filesDir/container/pulseaudio
     * Verifica al final que exista /bin/sh, /usr/bin/sh, /bin/bash o /usr/bin/bash.
     */
    suspend fun reinstallEmbeddedContainer(
        onStatus: (String) -> Unit = {}
    ): Result<Pair<Float, ExtractStats>> = withContext(Dispatchers.IO) {
        if (!hasBundledBaseContainer()) {
            return@withContext Result.failure(
                Exception("No se encontró assets/$BUNDLED_WINLATOR_DIR/rootfs.tzst en la aplicación.")
            )
        }

        val containerDir = File(context.filesDir, "container").apply { mkdirs() }
        val targetRootfs = File(containerDir, "rootfs")
        val tempRootfs = File(context.cacheDir, "bundled_rootfs.tzst")
        val tempPatches = File(context.cacheDir, "bundled_rootfs_patches.tzst")
        val tempPulse = File(context.cacheDir, "bundled_pulseaudio.tzst")

        try {
            onStatus("Copiando rootfs.tzst incluido...")
            copyAssetToFile("$BUNDLED_WINLATOR_DIR/rootfs.tzst", tempRootfs)

            // 1) Limpiar y extraer rootfs.tzst completo primero
            if (targetRootfs.exists()) {
                targetRootfs.deleteRecursively()
            }
            targetRootfs.mkdirs()

            onStatus("Extrayendo rootfs.tzst...")
            val (rootfsFormat, rootfsStats) = extractArchiveInto(tempRootfs, targetRootfs, targetRootfs.canonicalPath)
            if (rootfsFormat == ArchiveFormat.UNKNOWN) {
                return@withContext Result.failure(Exception("Formato no soportado en rootfs.tzst."))
            }
            flattenSingleWrapperDirIfNeeded(targetRootfs)
            var totalStats = rootfsStats
            onStatus("rootfs.tzst listo (${rootfsStats.summary()}).")

            // 2) Aplicar parches encima SIN limpiar targetRootfs
            if (assetExists("$BUNDLED_WINLATOR_DIR/rootfs_patches.tzst")) {
                onStatus("Aplicando parches (rootfs_patches.tzst)...")
                copyAssetToFile("$BUNDLED_WINLATOR_DIR/rootfs_patches.tzst", tempPatches)
                val (_, patchStats) = extractArchiveInto(tempPatches, targetRootfs, targetRootfs.canonicalPath)
                totalStats = totalStats.plus(patchStats)
                onStatus("Parches aplicados (${patchStats.summary()}).")
            }

            // 3) Preparar pulseaudio.tzst en carpeta separada
            if (assetExists("$BUNDLED_WINLATOR_DIR/pulseaudio.tzst")) {
                onStatus("Preparando audio (pulseaudio.tzst)...")
                val pulseDir = File(containerDir, "pulseaudio").apply { mkdirs() }
                copyAssetToFile("$BUNDLED_WINLATOR_DIR/pulseaudio.tzst", tempPulse)
                extractArchiveInto(tempPulse, pulseDir, pulseDir.canonicalPath)
            }

            // 3.5) Instalar libGL.so.1.7.0 (Mesa VirGL/Zink Xlib-GLX) para resolver el symlink libGL.so.1 del rootfs
            onStatus("Instalando OpenGL (VirGL/Zink)...")
            ensureBundledGlDriverInstalled(targetRootfs, useVirgl = true) { msg -> onStatus(msg) }

            // 4) Verificar estructura real del rootfs (sin exigir /bin/sh para Winlator)
            onStatus("Verificando estructura del contenedor...")
            if (!isValidRootfsStructure(targetRootfs)) {
                val diag = describeRootfsShellDiagnostics()
                prefs.edit().putBoolean(KEY_BUNDLED_ROOTFS_INSTALLED, false).apply()
                return@withContext Result.failure(
                    Exception(
                        "Extracción incompleta o corrupta (${totalStats.summary()}). $diag"
                    )
                )
            }

            prefs.edit().putBoolean(KEY_BUNDLED_ROOTFS_INSTALLED, true).apply()
            Result.success(calculateSizeMb(targetRootfs) to totalStats)
        } catch (e: Exception) {
            Result.failure(e)
        } finally {
            tempRootfs.takeIf { it.exists() }?.delete()
            tempPatches.takeIf { it.exists() }?.delete()
            tempPulse.takeIf { it.exists() }?.delete()
        }
    }

    /**
     * Extrae vortek-3.0.tzst (libvulkan_vortek.so + vortek_icd.aarch64.json) dentro del rootfs
     * y asegura permisos de ejecución para que Wine/DXVK puedan cargar el ICD Vulkan de Vortek.
     */
    fun ensureBundledVortekInstalled(
        rootfsDir: File,
        onLog: (String) -> Unit = {}
    ): Boolean {
        val assetPath = "$BUNDLED_WINLATOR_DIR/graphics_driver/vortek-3.0.tzst"
        val targetLib = File(rootfsDir, "usr/lib/libvulkan_vortek.so")
        val targetIcd = File(rootfsDir, "usr/share/vulkan/icd.d/vortek_icd.aarch64.json")
        if (targetLib.isFile && targetIcd.isFile) {
            runCatching { Os.chmod(targetLib.absolutePath, 493) } // 0755
            return true
        }
        if (!assetExists(assetPath)) {
            onLog("WARN: No se encontró $assetPath en assets.")
            return false
        }
        val tempArchive = File(context.cacheDir, "bundled_vortek_3.0.tzst")
        return try {
            onLog("Instalando driver Vulkan Vortek 3.0 en el rootfs...")
            copyAssetToFile(assetPath, tempArchive)
            extractArchiveInto(tempArchive, rootfsDir, rootfsDir.canonicalPath)
            if (targetLib.isFile) {
                runCatching { Os.chmod(targetLib.absolutePath, 493) } // 0755
            }
            val ok = targetLib.isFile && targetIcd.isFile
            if (ok) {
                onLog("Vortek 3.0 listo: ${targetLib.name} (${targetLib.length() / 1024} KB) + ${targetIcd.name}")
            } else {
                onLog("WARN: Extracción de vortek-3.0.tzst incompleta (lib=${targetLib.isFile}, icd=${targetIcd.isFile}).")
            }
            ok
        } catch (e: Exception) {
            onLog("WARN: Error instalando Vortek 3.0: ${e.message}")
            false
        } finally {
            tempArchive.takeIf { it.exists() }?.delete()
        }
    }

    /**
     * Inyecta las DLLs de DXVK 1.10.3 (d3d11.dll, dxgi.dll, d3d10core.dll, d3d9.dll) en
     * drive_c/windows/system32 (64-bit) y drive_c/windows/syswow64 (32-bit) del prefijo Wine.
     */
    fun ensureBundledDxvk1103Installed(
        prefixDir: File,
        onLog: (String) -> Unit = {}
    ): Boolean {
        val assetPath = "$BUNDLED_WINLATOR_DIR/dxwrapper/dxvk-1.10.3.tzst"
        val windowsDir = File(prefixDir, "drive_c/windows").apply { mkdirs() }
        val marker = File(windowsDir, ".uni_dxvk_version")
        val d3d11 = File(windowsDir, "system32/d3d11.dll")
        val dxgi = File(windowsDir, "system32/dxgi.dll")
        val current = runCatching { marker.takeIf { it.isFile }?.readText()?.trim() }.getOrNull()
        if (current == "dxvk-1.10.3" && d3d11.isFile && dxgi.isFile) {
            return true
        }
        if (!assetExists(assetPath)) {
            onLog("WARN: No se encontró $assetPath en assets.")
            return false
        }
        val tempArchive = File(context.cacheDir, "bundled_dxvk_1.10.3.tzst")
        return try {
            onLog("Inyectando DXVK 1.10.3 (system32 + syswow64) en el prefijo Wine...")
            copyAssetToFile(assetPath, tempArchive)
            extractArchiveInto(tempArchive, windowsDir, windowsDir.canonicalPath)
            val ok = d3d11.isFile && dxgi.isFile
            if (ok) {
                runCatching { marker.writeText("dxvk-1.10.3") }
                onLog("DXVK 1.10.3 instalado en prefijo (d3d11=${d3d11.length() / 1024} KB, dxgi=${dxgi.length() / 1024} KB).")
            } else {
                onLog("WARN: No se encontraron d3d11.dll/dxgi.dll tras extraer dxvk-1.10.3.tzst.")
            }
            ok
        } catch (e: Exception) {
            onLog("WARN: Error inyectando DXVK 1.10.3: ${e.message}")
            false
        } finally {
            tempArchive.takeIf { it.exists() }?.delete()
        }
    }

    /**
     * Extrae usr/lib/libGL.so.1.7.0 desde virgl-23.1.9.tzst (GPU universal OpenGL ES via VirGL)
     * o zink-22.2.5.tzst (GPU Adreno Vulkan via Turnip) dentro del rootfs.
     * Usa el marcador .uni_gl_driver para sustituir automáticamente la librería al cambiar de backend.
     */
    fun ensureBundledGlDriverInstalled(
        rootfsDir: File,
        useVirgl: Boolean,
        onLog: (String) -> Unit = {}
    ): Boolean {
        val flavor = if (useVirgl) "virgl-23.1.9" else "zink-22.2.5"
        val assetPath = "$BUNDLED_WINLATOR_DIR/graphics_driver/$flavor.tzst"
        val targetLib = File(rootfsDir, "usr/lib/libGL.so.1.7.0")
        val markerFile = File(rootfsDir, "usr/lib/.uni_gl_driver")
        val currentFlavor = runCatching { markerFile.takeIf { it.isFile }?.readText()?.trim() }.getOrNull()

        if (targetLib.isFile && targetLib.length() > 1024L && currentFlavor == flavor) {
            return true
        }
        if (!assetExists(assetPath)) {
            onLog("WARN: Asset $assetPath no encontrado; libGL.so.1 podría faltar.")
            return targetLib.isFile
        }
        val tempArchive = File(context.cacheDir, "bundled_${flavor}.tzst")
        return try {
            onLog("Instalando Mesa OpenGL ($flavor -> usr/lib/libGL.so.1.7.0)...")
            copyAssetToFile(assetPath, tempArchive)
            val (_, stats) = extractArchiveInto(tempArchive, rootfsDir, rootfsDir.canonicalPath)
            runCatching { Os.chmod(targetLib.absolutePath, 493) }
            targetLib.setExecutable(true, false)
            val ok = targetLib.isFile && targetLib.length() > 1024L
            if (ok) {
                runCatching { markerFile.writeText(flavor) }
                onLog("Mesa OpenGL $flavor instalado (${stats.files} archivo(s), ${targetLib.length() / 1024} KB).")
            } else {
                onLog("WARN: No se encontró usr/lib/libGL.so.1.7.0 tras extraer $flavor.tzst.")
            }
            ok
        } catch (e: Exception) {
            onLog("WARN: Error instalando Mesa OpenGL ($flavor): ${e.message}")
            false
        } finally {
            tempArchive.takeIf { it.exists() }?.delete()
        }
    }

    fun ensureBundledZinkGlInstalled(
        rootfsDir: File,
        onLog: (String) -> Unit = {}
    ): Boolean = ensureBundledGlDriverInstalled(rootfsDir, useVirgl = false, onLog = onLog)

    /**
     * Garantiza que los módulos de PulseAudio (module-native-protocol-unix.so, module-aaudio-sink.so,
     * libprotocol-native.so) estén extraídos en filesDir/container/pulseaudio/modules.
     */
    fun ensurePulseAudioModulesInstalled(
        onLog: (String) -> Unit = {}
    ): File? {
        val pulseDir = File(context.filesDir, "container/pulseaudio")
        val modulesDir = File(pulseDir, "modules")
        val unixMod = File(modulesDir, "module-native-protocol-unix.so")
        val aaudioMod = File(modulesDir, "module-aaudio-sink.so")
        if (unixMod.isFile && aaudioMod.isFile) {
            return pulseDir
        }
        val assetPath = "$BUNDLED_WINLATOR_DIR/pulseaudio.tzst"
        if (!assetExists(assetPath)) {
            onLog("WARN: Asset $assetPath no encontrado; PulseAudio embebido no disponible.")
            return null
        }
        val tempPulse = File(context.cacheDir, "bundled_pulseaudio_ondemand.tzst")
        return try {
            onLog("Extrayendo módulos PulseAudio (AAudio)...")
            pulseDir.mkdirs()
            copyAssetToFile(assetPath, tempPulse)
            val (_, stats) = extractArchiveInto(tempPulse, pulseDir, pulseDir.canonicalPath)
            if (unixMod.isFile && aaudioMod.isFile) {
                onLog("Módulos PulseAudio listos (${stats.files} archivo(s)).")
                pulseDir
            } else {
                onLog("WARN: No se encontraron módulos PulseAudio tras extraer pulseaudio.tzst.")
                null
            }
        } catch (e: Exception) {
            onLog("WARN: Error extrayendo pulseaudio.tzst: ${e.message}")
            null
        } finally {
            tempPulse.takeIf { it.exists() }?.delete()
        }
    }

    /**
     * Re-extrae un runtime ya instalado sin borrar su comprimido descargado ni los assets incluidos.
     */
    suspend fun reextractRuntime(
        pkg: RuntimePackage,
        onStatus: (String) -> Unit = {}
    ): Result<Pair<RuntimePackage, ExtractStats>> = withContext(Dispatchers.IO) {
        try {
            // Caso 1: paquete incluido en assets/winlator/
            if (!pkg.bundledAssetPath.isNullOrBlank()) {
                val tempName = sanitizeFileName(pkg.bundledAssetPath.substringAfterLast("/"))
                val tempFile = File(context.cacheDir, "reextract_$tempName")
                try {
                    onStatus("Recargando ${pkg.name}...")
                    copyAssetToFile(pkg.bundledAssetPath, tempFile)
                    val targetDir = pkg.extractedPath?.let { File(it) }
                        ?: File(folderFor(pkg.type), sanitizeFileName(stripArchiveExtension(tempFile.name)))
                    if (targetDir.exists()) targetDir.deleteRecursively()
                    targetDir.mkdirs()

                    val (format, stats) = extractArchiveInto(tempFile, targetDir, targetDir.canonicalPath)
                    if (format == ArchiveFormat.UNKNOWN) {
                        return@withContext Result.failure(Exception("Formato no soportado (${tempFile.name})."))
                    }
                    val updatedPkg = pkg.copy(
                        installed = true,
                        sizeMb = calculateSizeMb(targetDir),
                        extractedPath = targetDir.absolutePath
                    )
                    val updatedList = loadInstalledRecords().filterNot { it.id == updatedPkg.id } + updatedPkg
                    saveInstalledRecords(updatedList)
                    return@withContext Result.success(updatedPkg to stats)
                } finally {
                    tempFile.takeIf { it.exists() }?.delete()
                }
            }

            // Caso 2: archivo comprimido local conservado en localPath
            val localArchive = pkg.localPath?.let { File(it) }?.takeIf { it.exists() }
            if (localArchive != null && detectArchiveFormat(localArchive) != ArchiveFormat.UNKNOWN) {
                onStatus("Re-extrayendo ${localArchive.name}...")
                val targetDir = pkg.extractedPath?.let { File(it) }
                    ?: File(folderFor(pkg.type), sanitizeFileName(stripArchiveExtension(localArchive.name)))
                if (targetDir.exists()) targetDir.deleteRecursively()
                targetDir.mkdirs()

                val (_, stats) = extractArchiveInto(localArchive, targetDir, targetDir.canonicalPath)
                val updatedPkg = pkg.copy(
                    installed = true,
                    sizeMb = calculateSizeMb(targetDir),
                    extractedPath = targetDir.absolutePath
                )
                val updatedList = loadInstalledRecords().filterNot { it.id == updatedPkg.id } + updatedPkg
                saveInstalledRecords(updatedList)
                return@withContext Result.success(updatedPkg to stats)
            }

            Result.failure(
                Exception("No se encontró el archivo comprimido original de ${pkg.name} para re-extraer.")
            )
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Copia un paquete incluido en assets/winlator/ a un archivo temporal, lo extrae y lo registra.
     */
    suspend fun installBundledRuntime(
        pkg: RuntimePackage,
        onStatus: (String) -> Unit = {}
    ): Result<RuntimePackage> = withContext(Dispatchers.IO) {
        val assetPath = pkg.bundledAssetPath?.takeIf { it.isNotBlank() }
            ?: return@withContext Result.failure(IllegalArgumentException("Este paquete no está incluido en assets."))

        val tempName = sanitizeFileName(assetPath.substringAfterLast("/"))
        val tempFile = File(context.cacheDir, "bundled_$tempName")
        try {
            onStatus("Copiando ${pkg.name} incluido...")
            copyAssetToFile(assetPath, tempFile)

            val extractResult = extractRuntime(tempFile, pkg.type, onStatus)
            val extractedDir = extractResult.getOrElse { return@withContext Result.failure(it) }

            val sizeMb = calculateSizeMb(extractedDir)
            val installed = pkg.copy(
                installed = true,
                sizeMb = sizeMb,
                localPath = null,
                extractedPath = extractedDir.absolutePath
            )

            val updated = loadInstalledRecords().filterNot {
                it.id == installed.id || it.extractedPath == installed.extractedPath
            } + installed
            saveInstalledRecords(updated)
            Result.success(installed)
        } catch (e: Exception) {
            Result.failure(e)
        } finally {
            tempFile.takeIf { it.exists() }?.delete()
        }
    }

    private fun assetExists(assetPath: String): Boolean {
        val parent = assetPath.substringBeforeLast("/", "")
        val fileName = assetPath.substringAfterLast("/")
        return try {
            context.assets.list(parent)?.contains(fileName) == true
        } catch (_: Exception) {
            false
        }
    }

    private fun copyAssetToFile(assetPath: String, destination: File) {
        destination.parentFile?.mkdirs()
        context.assets.open(assetPath).use { input ->
            destination.outputStream().use { output ->
                input.copyTo(output, bufferSize = 32 * 1024)
                output.flush()
            }
        }
    }

    private fun getAssetSizeMb(assetPath: String): Float {
        return try {
            context.assets.openFd(assetPath).use { fd ->
                fd.length / (1024f * 1024f)
            }
        } catch (_: Exception) {
            try {
                context.assets.open(assetPath).use { input ->
                    var total = 0L
                    val buf = ByteArray(16 * 1024)
                    var read: Int
                    while (input.read(buf).also { read = it } != -1) {
                        total += read
                    }
                    total / (1024f * 1024f)
                }
            } catch (_: Exception) {
                0f
            }
        }
    }

    /**
     * Importa un archivo rootfs local (.tar.xz, .tar.gz, .tar, .zip) y lo extrae directamente
     * en filesDir/container/rootfs conservando permisos de ejecución y validando Zip Slip.
     */
    suspend fun importRootfs(
        uri: Uri,
        onStatus: (String) -> Unit = {}
    ): Result<Float> = withContext(Dispatchers.IO) {
        val fileName = sanitizeFileName(
            resolveDisplayName(uri) ?: "rootfs_${System.currentTimeMillis()}.tar.xz"
        )
        val tempArchive = File(context.cacheDir, "import_$fileName")
        try {
            onStatus("Copiando rootfs ($fileName)...")
            context.contentResolver.openInputStream(uri)?.use { input ->
                tempArchive.outputStream().use { output ->
                    input.copyTo(output)
                }
            } ?: return@withContext Result.failure(Exception("No se pudo abrir el archivo rootfs seleccionado."))

            val result = extractRootfsFromArchive(tempArchive, onStatus)
            result
        } catch (e: Exception) {
            Result.failure(e)
        } finally {
            tempArchive.takeIf { it.exists() }?.delete()
        }
    }

    /**
     * Descarga un archivo rootfs desde URL y lo extrae directamente en filesDir/container/rootfs.
     */
    suspend fun downloadAndInstallRootfs(
        urlString: String,
        onProgress: (Int) -> Unit,
        onStatus: (String) -> Unit
    ): Result<Float> = withContext(Dispatchers.IO) {
        val trimmed = urlString.trim()
        if (trimmed.isBlank() || (!trimmed.startsWith("http://") && !trimmed.startsWith("https://"))) {
            return@withContext Result.failure(IllegalArgumentException("URL de rootfs inválida."))
        }

        var partFile: File? = null
        var tempArchive: File? = null
        var connection: HttpURLConnection? = null
        try {
            onStatus("Descargando rootfs 0%...")
            val url = URL(trimmed)
            connection = (url.openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = true
                connectTimeout = 20_000
                readTimeout = 30_000
                requestMethod = "GET"
                setRequestProperty("User-Agent", "UniPlayerPlus-Android")
            }

            val code = connection.responseCode
            if (code !in 200..299) {
                return@withContext Result.failure(Exception("Error HTTP $code al descargar el rootfs."))
            }

            val resolvedName = extractFileName(
                originalUrl = trimmed,
                finalUrl = connection.url?.toString(),
                contentDisposition = connection.getHeaderField("Content-Disposition"),
                type = RuntimeType.WINE
            )
            val fileName = sanitizeFileName(resolvedName)
            tempArchive = File(context.cacheDir, "rootfs_$fileName")
            partFile = File(context.cacheDir, "rootfs_$fileName.part")
            if (partFile.exists()) partFile.delete()

            val totalBytes = connection.contentLengthLong
            var downloadedBytes = 0L
            var lastReported = -1

            connection.inputStream.use { input ->
                partFile.outputStream().use { output ->
                    val buffer = ByteArray(16 * 1024)
                    var read: Int
                    while (input.read(buffer).also { read = it } != -1) {
                        output.write(buffer, 0, read)
                        downloadedBytes += read
                        if (totalBytes > 0L) {
                            val pct = ((downloadedBytes * 100L) / totalBytes).toInt().coerceIn(0, 100)
                            if (pct != lastReported) {
                                lastReported = pct
                                onProgress(pct)
                                onStatus("Descargando rootfs $pct%...")
                            }
                        }
                    }
                    output.flush()
                }
            }

            if (tempArchive.exists()) tempArchive.delete()
            if (!partFile.renameTo(tempArchive)) {
                return@withContext Result.failure(Exception("No se pudo finalizar el archivo rootfs descargado."))
            }
            onProgress(100)
            extractRootfsFromArchive(tempArchive, onStatus)
        } catch (e: Exception) {
            Result.failure(e)
        } finally {
            connection?.disconnect()
            partFile?.takeIf { it.exists() }?.delete()
            tempArchive?.takeIf { it.exists() }?.delete()
        }
    }

    private suspend fun extractRootfsFromArchive(
        archiveFile: File,
        onStatus: (String) -> Unit
    ): Result<Float> = withContext(Dispatchers.IO) {
        val targetRootfs = File(File(context.filesDir, "container"), "rootfs")
        if (targetRootfs.exists()) {
            targetRootfs.deleteRecursively()
        }
        targetRootfs.mkdirs()

        val canonicalDestDir = targetRootfs.canonicalPath
        try {
            onStatus("Extrayendo rootfs (${archiveFile.name})...")
            val (format, _) = extractArchiveInto(archiveFile, targetRootfs, canonicalDestDir)
            if (format == ArchiveFormat.UNKNOWN) {
                targetRootfs.deleteRecursively()
                targetRootfs.mkdirs()
                return@withContext Result.failure(
                    Exception("Formato de rootfs no soportado (${archiveFile.name}). Usa .zip, .tar, .tar.gz, .tar.xz o .tzst.")
                )
            }

            // Si el archivo comprimido venía envuelto en una sola subcarpeta (ej. ubuntu-rootfs/bin), aplanar
            flattenSingleWrapperDirIfNeeded(targetRootfs)
            if (!isValidRootfsStructure(targetRootfs)) {
                val diag = describeRootfsShellDiagnostics()
                return@withContext Result.failure(
                    Exception("Rootfs incompleto o corrupto: no tiene estructura válida. $diag")
                )
            }
            Result.success(calculateSizeMb(targetRootfs))
        } catch (e: Exception) {
            targetRootfs.deleteRecursively()
            targetRootfs.mkdirs()
            Result.failure(e)
        }
    }

    private fun flattenSingleWrapperDirIfNeeded(rootfs: File) {
        val entries = rootfs.listFiles() ?: return
        if (entries.size != 1 || !entries[0].isDirectory) return
        val wrapper = entries[0]
        val looksLikeRootfs = File(wrapper, "bin").isDirectory ||
            File(wrapper, "usr").isDirectory ||
            File(wrapper, "etc").isDirectory
        if (!looksLikeRootfs) return

        val children = wrapper.listFiles() ?: return
        for (child in children) {
            val dest = File(rootfs, child.name)
            if (!dest.exists()) {
                child.renameTo(dest)
            }
        }
        if (wrapper.listFiles().isNullOrEmpty()) {
            wrapper.delete()
        }
    }

    /**
     * Devuelve los paquetes recomendados por defecto (marcando installed=true si ya existe su archivo o carpeta extraída)
     * junto con cualquier paquete adicional importado o descargado por el usuario.
     */
    fun listRuntimes(): List<RuntimePackage> {
        val installedRecords = loadInstalledRecords().filter { record ->
            val extractedOk = !record.extractedPath.isNullOrBlank() && File(record.extractedPath).exists()
            val localOk = !record.localPath.isNullOrBlank() && File(record.localPath).exists()
            extractedOk || localOk
        }

        // Sincronizar por si algún archivo/carpeta se eliminó externamente
        saveInstalledRecords(installedRecords)

        val recommended = defaultRecommendedRuntimes().map { rec ->
            val match = installedRecords.firstOrNull {
                it.type == rec.type && it.name.equals(rec.name, ignoreCase = true)
            }
            match?.copy(
                downloadUrl = rec.downloadUrl,
                githubRepo = rec.githubRepo,
                assetFilter = rec.assetFilter,
                bundledAssetPath = rec.bundledAssetPath
            ) ?: rec
        }

        val bundled = bundledAssetRuntimes().map { pkg ->
            val match = installedRecords.firstOrNull {
                it.id == pkg.id || (it.type == pkg.type && it.name.equals(pkg.name, ignoreCase = true))
            }
            match?.copy(bundledAssetPath = pkg.bundledAssetPath) ?: pkg
        }

        val knownIds = (recommended + bundled).map { it.id }.toSet()
        val customInstalled = installedRecords.filter { inst ->
            inst.id !in knownIds
        }

        return bundled + recommended + customInstalled
    }

    /**
     * Consulta la última release oficial en GitHub y devuelve el browser_download_url
     * del primer asset cuyo nombre coincida con pkg.assetFilter.
     */
    suspend fun resolveLatestReleaseUrl(pkg: RuntimePackage): Result<String> = withContext(Dispatchers.IO) {
        val repo = pkg.githubRepo?.trim().orEmpty()
        if (repo.isBlank()) {
            return@withContext Result.failure(
                IllegalArgumentException("Este paquete no tiene repositorio de GitHub configurado.")
            )
        }
        val filter = pkg.assetFilter?.trim().orEmpty()
        var connection: HttpURLConnection? = null
        try {
            val apiUrl = URL("https://api.github.com/repos/$repo/releases/latest")
            connection = (apiUrl.openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = true
                connectTimeout = 15_000
                readTimeout = 20_000
                requestMethod = "GET"
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "UniPlayerPlus-Android")
            }

            val code = connection.responseCode
            if (code !in 200..299) {
                val detail = if (code == 403) "límite de peticiones de GitHub alcanzado" else "HTTP $code"
                return@withContext Result.failure(
                    Exception("No se pudo consultar $repo ($detail).")
                )
            }

            val body = connection.inputStream.bufferedReader().use { it.readText() }
            val json = JSONObject(body)
            val assets = json.optJSONArray("assets")
                ?: return@withContext Result.failure(
                    Exception("La última release de $repo no contiene archivos descargables.")
                )

            var firstAnyMatch: String? = null
            for (i in 0 until assets.length()) {
                val asset = assets.optJSONObject(i) ?: continue
                val name = asset.optString("name")
                val downloadUrl = asset.optString("browser_download_url")
                if (downloadUrl.isBlank()) continue
                val matches = if (filter.isBlank()) true else name.contains(filter, ignoreCase = true)
                if (matches) {
                    if (hasSupportedArchiveExtension(name)) {
                        return@withContext Result.success(downloadUrl)
                    }
                    if (firstAnyMatch == null) {
                        firstAnyMatch = downloadUrl
                    }
                }
            }
            if (firstAnyMatch != null) {
                return@withContext Result.success(firstAnyMatch)
            }

            Result.failure(
                Exception("No se encontró un archivo que coincida con \"$filter\" en la última release de $repo.")
            )
        } catch (e: Exception) {
            Result.failure(e)
        } finally {
            connection?.disconnect()
        }
    }

    /**
     * Descarga un runtime en streaming desde pkg.downloadUrl hacia filesDir/runtimes/<tipo>/
     * usando un archivo temporal .part que se renombra al completar.
     */
    suspend fun downloadRuntime(
        pkg: RuntimePackage,
        onProgress: (Int) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        val urlString = pkg.downloadUrl?.trim().orEmpty()
        if (urlString.isBlank() || (!urlString.startsWith("http://") && !urlString.startsWith("https://"))) {
            return@withContext Result.failure(IllegalArgumentException("URL de descarga inválida."))
        }

        var partFile: File? = null
        var connection: HttpURLConnection? = null
        try {
            val url = URL(urlString)
            connection = (url.openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = true
                connectTimeout = 20_000
                readTimeout = 30_000
                requestMethod = "GET"
                setRequestProperty("User-Agent", "UniPlayerPlus-Android")
            }

            val code = connection.responseCode
            if (code !in 200..299) {
                return@withContext Result.failure(Exception("Error HTTP $code al descargar el paquete."))
            }

            val targetDir = folderFor(pkg.type)
            val resolvedName = extractFileName(
                originalUrl = urlString,
                finalUrl = connection.url?.toString(),
                contentDisposition = connection.getHeaderField("Content-Disposition"),
                type = pkg.type
            )
            val fileName = sanitizeFileName(resolvedName)
            val finalFile = File(targetDir, fileName)
            partFile = File(targetDir, "$fileName.part")
            if (partFile.exists()) partFile.delete()

            val totalBytes = connection.contentLengthLong
            var downloadedBytes = 0L
            var lastReported = -1

            connection.inputStream.use { input ->
                partFile.outputStream().use { output ->
                    val buffer = ByteArray(16 * 1024)
                    var read: Int
                    while (input.read(buffer).also { read = it } != -1) {
                        output.write(buffer, 0, read)
                        downloadedBytes += read
                        if (totalBytes > 0L) {
                            val pct = ((downloadedBytes * 100L) / totalBytes).toInt().coerceIn(0, 100)
                            if (pct != lastReported) {
                                lastReported = pct
                                onProgress(pct)
                            }
                        }
                    }
                    output.flush()
                }
            }

            if (finalFile.exists()) finalFile.delete()
            if (!partFile.renameTo(finalFile)) {
                return@withContext Result.failure(Exception("No se pudo finalizar el archivo descargado."))
            }
            onProgress(100)
            Result.success(finalFile)
        } catch (e: Exception) {
            partFile?.takeIf { it.exists() }?.delete()
            Result.failure(e)
        } finally {
            connection?.disconnect()
        }
    }

    /**
     * Extrae .zip, .tar.gz/.tgz o .tar.xz/.txz en filesDir/runtimes/<tipo>/<nombre>/
     * con protección contra Zip Slip y preservación de permisos ejecutables.
     */
    suspend fun extractRuntime(
        archiveFile: File,
        type: RuntimeType,
        onStatus: (String) -> Unit = {}
    ): Result<File> = withContext(Dispatchers.IO) {
        if (!archiveFile.exists()) {
            return@withContext Result.failure(Exception("El archivo comprimido no existe."))
        }

        val folderName = sanitizeFileName(stripArchiveExtension(archiveFile.name)).ifBlank {
            "${type.folderName}_${System.currentTimeMillis()}"
        }
        val destDir = File(folderFor(type), folderName)
        if (destDir.exists()) {
            destDir.deleteRecursively()
        }
        destDir.mkdirs()

        val canonicalDestDir = destDir.canonicalPath

        try {
            onStatus("Extrayendo ${archiveFile.name}...")
            val (format, _) = extractArchiveInto(archiveFile, destDir, canonicalDestDir)
            if (format == ArchiveFormat.UNKNOWN) {
                destDir.deleteRecursively()
                return@withContext Result.failure(
                    Exception("Formato no soportado (${archiveFile.name}). Usa .zip, .tar, .tar.gz, .tar.xz o .tzst.")
                )
            }
            Result.success(destDir)
        } catch (e: Exception) {
            destDir.deleteRecursively()
            Result.failure(e)
        }
    }

    /**
     * Descarga, extrae y registra un paquete desde URL. Elimina el comprimido temporal si la extracción termina bien.
     */
    suspend fun downloadAndInstallRuntime(
        pkg: RuntimePackage,
        onProgress: (Int) -> Unit,
        onStatus: (String) -> Unit
    ): Result<RuntimePackage> = withContext(Dispatchers.IO) {
        onStatus("Descargando 0%...")
        val downloadResult = downloadRuntime(pkg) { pct ->
            onProgress(pct)
            onStatus("Descargando $pct%...")
        }
        val archiveFile = downloadResult.getOrElse { return@withContext Result.failure(it) }

        val extractResult = extractRuntime(archiveFile, pkg.type, onStatus)
        val extractedDir = extractResult.getOrElse { err ->
            return@withContext Result.failure(err)
        }

        // Borrar archivo temporal solo si la extracción terminó bien
        archiveFile.delete()

        val sizeMb = calculateSizeMb(extractedDir)
        val installed = pkg.copy(
            id = if (pkg.id.startsWith("url-")) UUID.randomUUID().toString() else pkg.id,
            name = pkg.name.ifBlank { extractedDir.name },
            version = pkg.version.ifBlank { inferVersion(extractedDir.name) },
            installed = true,
            sizeMb = sizeMb,
            localPath = null,
            extractedPath = extractedDir.absolutePath
        )

        val updated = loadInstalledRecords().filterNot {
            it.id == installed.id || it.extractedPath == installed.extractedPath
        } + installed
        saveInstalledRecords(updated)
        Result.success(installed)
    }

    /**
     * Importa un paquete local desde un Uri, lo copia a filesDir/runtimes/<tipo>/,
     * lo extrae automáticamente y borra el archivo comprimido temporal solo si la extracción tuvo éxito.
     */
    suspend fun importRuntime(
        uri: Uri,
        type: RuntimeType,
        onStatus: (String) -> Unit = {}
    ): Result<RuntimePackage> = withContext(Dispatchers.IO) {
        try {
            val fileName = sanitizeFileName(
                resolveDisplayName(uri) ?: "${type.folderName}_${System.currentTimeMillis()}.tar.xz"
            )
            val targetDir = folderFor(type)
            val archiveFile = File(targetDir, fileName)

            onStatus("Copiando $fileName...")
            context.contentResolver.openInputStream(uri)?.use { input ->
                archiveFile.outputStream().use { output ->
                    input.copyTo(output)
                }
            } ?: return@withContext Result.failure(Exception("No se pudo abrir el archivo seleccionado."))

            val isSupportedArchive = detectArchiveFormat(archiveFile) != ArchiveFormat.UNKNOWN

            val pkg = if (isSupportedArchive) {
                val extractResult = extractRuntime(archiveFile, type, onStatus)
                val extractedDir = extractResult.getOrElse { err ->
                    return@withContext Result.failure(err)
                }
                // Borrar archivo temporal solo si la extracción terminó bien
                archiveFile.delete()
                RuntimePackage(
                    id = UUID.randomUUID().toString(),
                    name = stripArchiveExtension(fileName).ifBlank { fileName },
                    type = type,
                    version = inferVersion(fileName),
                    installed = true,
                    sizeMb = calculateSizeMb(extractedDir),
                    localPath = null,
                    extractedPath = extractedDir.absolutePath
                )
            } else {
                RuntimePackage(
                    id = UUID.randomUUID().toString(),
                    name = fileName.substringBeforeLast(".").ifBlank { fileName },
                    type = type,
                    version = inferVersion(fileName),
                    installed = true,
                    sizeMb = archiveFile.length() / (1024f * 1024f),
                    localPath = archiveFile.absolutePath,
                    extractedPath = null
                )
            }

            val updated = loadInstalledRecords().filterNot {
                (pkg.extractedPath != null && it.extractedPath == pkg.extractedPath) ||
                    (pkg.localPath != null && it.localPath == pkg.localPath)
            } + pkg
            saveInstalledRecords(updated)
            Result.success(pkg)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun deleteRuntime(pkg: RuntimePackage): Boolean {
        var deleted = false
        pkg.extractedPath?.let { path ->
            val dir = File(path)
            if (dir.exists()) {
                deleted = dir.deleteRecursively() || deleted
            }
        }
        pkg.localPath?.let { path ->
            val file = File(path)
            if (file.exists()) {
                deleted = file.deleteRecursively() || deleted
            }
        }
        val updated = loadInstalledRecords().filterNot { it.id == pkg.id }
        saveInstalledRecords(updated)
        return deleted
    }

    /**
     * Elimina todos los paquetes (comprimidos y carpetas extraídas) en filesDir/runtimes/.
     */
    fun clearAllRuntimes(): Int {
        var count = 0
        RuntimeType.entries.forEach { type ->
            val dir = folderFor(type)
            dir.listFiles()?.forEach { entry ->
                if (entry.deleteRecursively()) {
                    count++
                }
            }
        }
        saveInstalledRecords(emptyList())
        return count
    }

    private fun extractZip(archiveFile: File, destDir: File, canonicalDestDir: String) {
        val canonicalPrefix = canonicalDestDir + File.separator
        ZipInputStream(BufferedInputStream(archiveFile.inputStream())).use { zip ->
            var entry = zip.nextEntry
            val buffer = ByteArray(16 * 1024)
            while (entry != null) {
                val outFile = File(destDir, entry.name)
                val canonicalTarget = outFile.canonicalPath
                if (canonicalTarget != canonicalDestDir && !canonicalTarget.startsWith(canonicalPrefix)) {
                    throw SecurityException("Entrada ZIP inválida (Zip Slip): ${entry.name}")
                }
                if (entry.isDirectory) {
                    outFile.mkdirs()
                } else {
                    outFile.parentFile?.mkdirs()
                    outFile.outputStream().use { out ->
                        var read: Int
                        while (zip.read(buffer).also { read = it } != -1) {
                            out.write(buffer, 0, read)
                        }
                    }
                }
                zip.closeEntry()
                entry = zip.nextEntry
            }
        }
    }

    private fun extractTar(tar: TarArchiveInputStream, destDir: File, canonicalDestDir: String): ExtractStats {
        var files = 0
        var symlinks = 0
        var hardlinks = 0
        var directories = 0
        var skippedErrors = 0
        val buffer = ByteArray(16 * 1024)

        var entry: TarArchiveEntry? = tar.nextEntry
        while (entry != null) {
            try {
                // Normalización léxica para prevenir Zip Slip SIN seguir symlinks legítimos de Linux
                val safeRelative = sanitizeTarEntryPath(entry.name)
                if (safeRelative == null) {
                    skippedErrors++
                    entry = tar.nextEntry
                    continue
                }
                if (safeRelative.isEmpty()) {
                    entry = tar.nextEntry
                    continue
                }
                val outFile = File(destDir, safeRelative)

                if (entry.isDirectory) {
                    outFile.parentFile?.mkdirs()
                    if (outFile.mkdirs() || outFile.isDirectory) {
                        directories++
                    }
                } else if (entry.isSymbolicLink) {
                    outFile.parentFile?.mkdirs()
                    try {
                        if (outFile.exists() || isSymlink(outFile)) {
                            outFile.delete()
                        }
                        Os.symlink(entry.linkName, outFile.absolutePath)
                        symlinks++
                    } catch (_: Exception) {
                        skippedErrors++
                    }
                } else if (entry.isLink) {
                    val safeLinkRel = sanitizeTarEntryPath(entry.linkName)
                    if (safeLinkRel.isNullOrEmpty()) {
                        skippedErrors++
                    } else {
                        val linkTarget = File(destDir, safeLinkRel)
                        outFile.parentFile?.mkdirs()
                        try {
                            if (outFile.exists() || isSymlink(outFile)) {
                                outFile.delete()
                            }
                            Os.link(linkTarget.absolutePath, outFile.absolutePath)
                            hardlinks++
                        } catch (_: Exception) {
                            try {
                                if (linkTarget.isFile) {
                                    linkTarget.copyTo(outFile, overwrite = true)
                                    hardlinks++
                                    if ((entry.mode and 0b001_001_001) != 0) {
                                        try {
                                            outFile.setExecutable(true, false)
                                        } catch (_: Exception) {
                                        }
                                    }
                                } else {
                                    skippedErrors++
                                }
                            } catch (_: Exception) {
                                skippedErrors++
                            }
                        }
                    }
                } else {
                    outFile.parentFile?.mkdirs()
                    if (isSymlink(outFile)) {
                        try {
                            outFile.delete()
                        } catch (_: Exception) {
                        }
                    }
                    outFile.outputStream().use { out ->
                        var read: Int
                        while (tar.read(buffer).also { read = it } != -1) {
                            out.write(buffer, 0, read)
                        }
                    }
                    files++
                    if (shouldBeExecutable(safeRelative, entry.mode)) {
                        applyExecutablePermissions(outFile)
                    }
                }
            } catch (_: Exception) {
                skippedErrors++
            }
            entry = try {
                tar.nextEntry
            } catch (_: Exception) {
                null
            }
        }
        return ExtractStats(
            files = files,
            symlinks = symlinks,
            hardlinks = hardlinks,
            directories = directories,
            skippedErrors = skippedErrors
        )
    }

    /**
     * Normaliza rutas TAR de forma léxica (sin seguir symlinks en disco).
     * Devuelve null si la ruta intenta salir del directorio destino (Zip Slip).
     */
    private fun sanitizeTarEntryPath(rawName: String): String? {
        val trimmed = rawName.replace('\\', '/').trimStart('/')
        val parts = trimmed.split('/')
        val normalized = ArrayList<String>(parts.size)
        for (part in parts) {
            when (part) {
                "", "." -> Unit
                ".." -> {
                    if (normalized.isEmpty()) return null
                    normalized.removeAt(normalized.lastIndex)
                }
                else -> normalized.add(part)
            }
        }
        return normalized.joinToString("/")
    }

    private fun shouldBeExecutable(relativePath: String, mode: Int): Boolean {
        if ((mode and 0b001_001_001) != 0) return true
        val lower = relativePath.lowercase()
        val fileName = lower.substringAfterLast("/")
        return lower.startsWith("bin/") ||
            lower.startsWith("sbin/") ||
            lower.contains("/bin/") ||
            lower.contains("/sbin/") ||
            fileName == "box64" ||
            fileName == "wine" ||
            fileName == "wine64" ||
            fileName == "wineserver" ||
            fileName == "wineboot" ||
            fileName == "ld-linux-aarch64.so.1"
    }

    private fun applyExecutablePermissions(file: File) {
        try {
            Os.chmod(file.absolutePath, 493) // 0755 octal
        } catch (_: Exception) {
        }
        try {
            file.setExecutable(true, false)
        } catch (_: Exception) {
        }
    }

    private fun isSymlink(file: File): Boolean {
        return try {
            val st = Os.lstat(file.absolutePath)
            (st.st_mode and 0xF000) == 0xA000
        } catch (_: Exception) {
            false
        }
    }

    private fun extractArchiveInto(
        archiveFile: File,
        destDir: File,
        canonicalDestDir: String
    ): Pair<ArchiveFormat, ExtractStats> {
        val format = detectArchiveFormat(archiveFile)
        val stats = when (format) {
            ArchiveFormat.ZIP -> {
                extractZip(archiveFile, destDir, canonicalDestDir)
                ExtractStats()
            }
            ArchiveFormat.TAR_GZ -> {
                BufferedInputStream(archiveFile.inputStream()).use { raw ->
                    GZIPInputStream(raw).use { gz ->
                        TarArchiveInputStream(gz).use { tar ->
                            extractTar(tar, destDir, canonicalDestDir)
                        }
                    }
                }
            }
            ArchiveFormat.TAR_XZ -> {
                BufferedInputStream(archiveFile.inputStream()).use { raw ->
                    XZInputStream(raw).use { xz ->
                        TarArchiveInputStream(xz).use { tar ->
                            extractTar(tar, destDir, canonicalDestDir)
                        }
                    }
                }
            }
            ArchiveFormat.TAR_ZST -> {
                BufferedInputStream(archiveFile.inputStream()).use { raw ->
                    ZstdInputStream(raw).use { zst ->
                        TarArchiveInputStream(zst).use { tar ->
                            extractTar(tar, destDir, canonicalDestDir)
                        }
                    }
                }
            }
            ArchiveFormat.TAR -> {
                BufferedInputStream(archiveFile.inputStream()).use { raw ->
                    TarArchiveInputStream(raw).use { tar ->
                        extractTar(tar, destDir, canonicalDestDir)
                    }
                }
            }
            ArchiveFormat.UNKNOWN -> ExtractStats()
        }
        return format to stats
    }

    private enum class ArchiveFormat {
        ZIP, TAR_GZ, TAR_XZ, TAR_ZST, TAR, UNKNOWN
    }

    private fun detectArchiveFormat(file: File): ArchiveFormat {
        // 1) Detectar por magic bytes (evita fallos cuando el archivo no trae extensión o fue renombrado)
        runCatching {
            val header = ByteArray(512)
            val bytesRead = file.inputStream().use { it.read(header) }
            if (bytesRead >= 4 &&
                header[0] == 0x28.toByte() && header[1] == 0xB5.toByte() &&
                header[2] == 0x2F.toByte() && header[3] == 0xFD.toByte()
            ) {
                return ArchiveFormat.TAR_ZST
            }
            if (bytesRead >= 2 && header[0] == 0x1F.toByte() && header[1] == 0x8B.toByte()) {
                return ArchiveFormat.TAR_GZ
            }
            if (bytesRead >= 6 &&
                header[0] == 0xFD.toByte() && header[1] == 0x37.toByte() &&
                header[2] == 0x7A.toByte() && header[3] == 0x58.toByte() &&
                header[4] == 0x5A.toByte() && header[5] == 0x00.toByte()
            ) {
                return ArchiveFormat.TAR_XZ
            }
            if (bytesRead >= 4 &&
                header[0] == 0x50.toByte() && header[1] == 0x4B.toByte() &&
                (header[2] == 0x03.toByte() || header[2] == 0x05.toByte() || header[2] == 0x07.toByte())
            ) {
                return ArchiveFormat.ZIP
            }
            if (bytesRead >= 262 &&
                header[257] == 'u'.code.toByte() && header[258] == 's'.code.toByte() &&
                header[259] == 't'.code.toByte() && header[260] == 'a'.code.toByte() &&
                header[261] == 'r'.code.toByte()
            ) {
                return ArchiveFormat.TAR
            }
        }

        // 2) Fallback por extensión
        val lower = file.name.lowercase()
        return when {
            lower.endsWith(".zip") -> ArchiveFormat.ZIP
            lower.endsWith(".tar.zst") || lower.endsWith(".tzst") || lower.endsWith(".zst") -> ArchiveFormat.TAR_ZST
            lower.endsWith(".tar.gz") || lower.endsWith(".tgz") -> ArchiveFormat.TAR_GZ
            lower.endsWith(".tar.xz") || lower.endsWith(".txz") -> ArchiveFormat.TAR_XZ
            lower.endsWith(".tar") -> ArchiveFormat.TAR
            else -> ArchiveFormat.UNKNOWN
        }
    }

    /**
     * Escanea los paquetes incluidos en assets/winlator/{box64,dxwrapper,graphics_driver}/
     * para registrarlos como disponibles en RuntimesScreen.
     */
    private fun bundledAssetRuntimes(): List<RuntimePackage> {
        val mappings = listOf(
            "box64" to RuntimeType.BOX64,
            "dxwrapper" to RuntimeType.DXVK,
            "graphics_driver" to RuntimeType.TURNIP
        )
        val result = mutableListOf<RuntimePackage>()
        for ((subDir, type) in mappings) {
            val assetDir = "$BUNDLED_WINLATOR_DIR/$subDir"
            val entries = try {
                context.assets.list(assetDir).orEmpty().sorted()
            } catch (_: Exception) {
                emptyArray<String>().toList()
            }
            for (name in entries) {
                val lower = name.lowercase()
                if (!lower.endsWith(".tzst") && !lower.endsWith(".tar.zst")) continue
                val assetPath = "$assetDir/$name"
                val displayName = stripArchiveExtension(name)
                result.add(
                    RuntimePackage(
                        id = "bundled-$subDir-${sanitizeFileName(displayName)}",
                        name = "$displayName (Incluido)",
                        type = type,
                        version = inferVersion(name),
                        installed = false,
                        sizeMb = getAssetSizeMb(assetPath),
                        bundledAssetPath = assetPath
                    )
                )
            }
        }
        return result
    }

    /**
     * Lista base de paquetes recomendados vinculados a sus repositorios oficiales de GitHub Releases.
     * Si downloadUrl es null, RuntimesScreen resuelve la última versión usando resolveLatestReleaseUrl().
     */
    private fun defaultRecommendedRuntimes(): List<RuntimePackage> = listOf(
        RuntimePackage(
            id = "rec-wine-9.20",
            name = "Wine 9.20 (WoW64)",
            type = RuntimeType.WINE,
            version = "9.20",
            installed = false,
            sizeMb = 185f,
            downloadUrl = null,
            githubRepo = "Kron4ek/Wine-Builds",
            assetFilter = "amd64-wow64.tar.xz"
        ),
        RuntimePackage(
            id = "rec-box64-0.4.4",
            name = "Box64 ARM64",
            type = RuntimeType.BOX64,
            version = "0.4.4",
            installed = false,
            sizeMb = 14f,
            downloadUrl = null,
            githubRepo = "ptitSeb/box64",
            assetFilter = "box64"
        ),
        RuntimePackage(
            id = "rec-dxvk-2.4.1",
            name = "DXVK",
            type = RuntimeType.DXVK,
            version = "2.4.1",
            installed = false,
            sizeMb = 28f,
            downloadUrl = null,
            githubRepo = "doitsujin/dxvk",
            assetFilter = ".tar.gz"
        ),
        RuntimePackage(
            id = "rec-turnip-24.2",
            name = "Turnip Vulkan (Adreno)",
            type = RuntimeType.TURNIP,
            version = "24.2.0",
            installed = false,
            sizeMb = 9f,
            downloadUrl = null,
            githubRepo = "K11MCH1/AdrenoToolsDrivers",
            assetFilter = ".zip"
        )
    )

    private fun loadInstalledRecords(): List<RuntimePackage> {
        val raw = prefs.getString(KEY_INSTALLED, "[]") ?: "[]"
        return try {
            val array = JSONArray(raw)
            buildList(array.length()) {
                for (i in 0 until array.length()) {
                    val o = array.getJSONObject(i)
                    val type = runCatching {
                        RuntimeType.valueOf(o.optString("type"))
                    }.getOrNull() ?: continue
                    add(
                        RuntimePackage(
                            id = o.optString("id"),
                            name = o.optString("name"),
                            type = type,
                            version = o.optString("version", "local"),
                            installed = true,
                            sizeMb = o.optDouble("sizeMb", 0.0).toFloat(),
                            localPath = o.optString("localPath").takeIf { it.isNotBlank() },
                            extractedPath = o.optString("extractedPath").takeIf { it.isNotBlank() }
                        )
                    )
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun saveInstalledRecords(records: List<RuntimePackage>) {
        val array = JSONArray()
        records.forEach { pkg ->
            array.put(
                JSONObject().apply {
                    put("id", pkg.id)
                    put("name", pkg.name)
                    put("type", pkg.type.name)
                    put("version", pkg.version)
                    put("sizeMb", pkg.sizeMb.toDouble())
                    put("localPath", pkg.localPath ?: "")
                    put("extractedPath", pkg.extractedPath ?: "")
                }
            )
        }
        prefs.edit().putString(KEY_INSTALLED, array.toString()).apply()
    }

    private fun calculateSizeMb(target: File): Float {
        if (!target.exists()) return 0f
        val bytes = target.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        return bytes / (1024f * 1024f)
    }

    private fun hasSupportedArchiveExtension(name: String): Boolean {
        val lower = name.lowercase()
        return lower.endsWith(".zip") ||
            lower.endsWith(".tar") ||
            lower.endsWith(".tar.zst") || lower.endsWith(".tzst") || lower.endsWith(".zst") ||
            lower.endsWith(".tar.gz") || lower.endsWith(".tgz") ||
            lower.endsWith(".tar.xz") || lower.endsWith(".txz")
    }

    private fun extractFileName(
        originalUrl: String,
        finalUrl: String?,
        contentDisposition: String?,
        type: RuntimeType
    ): String {
        // 1) Header HTTP Content-Disposition
        parseFileNameFromDisposition(contentDisposition)?.let { return it }

        // 2) Parámetros de query firmados (ej. GitHub release-assets: rscd / response-content-disposition)
        for (candidateUrl in listOfNotNull(finalUrl, originalUrl)) {
            val query = candidateUrl.substringAfter("?", "").substringBefore("#")
            if (query.isNotBlank()) {
                for (pair in query.split("&")) {
                    val key = pair.substringBefore("=").lowercase()
                    if (key == "response-content-disposition" || key == "rscd") {
                        val rawValue = pair.substringAfter("=", "")
                        val decoded = runCatching { URLDecoder.decode(rawValue, "UTF-8") }.getOrNull()
                        parseFileNameFromDisposition(decoded)?.let { return it }
                    }
                }
            }
        }

        // 3) Nombre del path (priorizando el que tenga extensión de archivo soportada)
        val finalPath = finalUrl?.substringBefore("?")?.substringBefore("#")?.substringAfterLast("/")
        if (!finalPath.isNullOrBlank() && hasSupportedArchiveExtension(finalPath)) {
            return finalPath
        }
        val origPath = originalUrl.substringBefore("?").substringBefore("#").substringAfterLast("/")
        if (origPath.isNotBlank() && hasSupportedArchiveExtension(origPath)) {
            return origPath
        }

        return finalPath?.takeIf { it.isNotBlank() }
            ?: origPath.ifBlank { "${type.folderName}_${System.currentTimeMillis()}.tar.xz" }
    }

    private fun parseFileNameFromDisposition(header: String?): String? {
        if (header.isNullOrBlank()) return null
        // Soporta filename*=UTF-8''archivo.tar.gz
        val utf8Match = Regex("""filename\*\s*=\s*[^']*'[^']*'([^;\r\n]+)""", RegexOption.IGNORE_CASE)
            .find(header)
        if (utf8Match != null) {
            val decoded = runCatching { URLDecoder.decode(utf8Match.groupValues[1].trim(), "UTF-8") }.getOrNull()
            if (!decoded.isNullOrBlank()) return decoded.substringAfterLast("/").substringAfterLast("\\")
        }
        // Soporta filename="archivo.tar.gz" o filename=archivo.tar.gz
        val plainMatch = Regex("""filename\s*=\s*"?([^";\r\n]+)"?""", RegexOption.IGNORE_CASE)
            .find(header)
        if (plainMatch != null) {
            val raw = plainMatch.groupValues[1].trim()
            if (raw.isNotBlank()) return raw.substringAfterLast("/").substringAfterLast("\\")
        }
        return null
    }

    private fun stripArchiveExtension(name: String): String {
        val lower = name.lowercase()
        return when {
            lower.endsWith(".tar.zst") -> name.dropLast(8)
            lower.endsWith(".tar.xz") -> name.dropLast(7)
            lower.endsWith(".tar.gz") -> name.dropLast(7)
            lower.endsWith(".tzst") -> name.dropLast(5)
            lower.endsWith(".tar") -> name.dropLast(4)
            lower.endsWith(".tgz") -> name.dropLast(4)
            lower.endsWith(".txz") -> name.dropLast(4)
            lower.endsWith(".zst") -> name.dropLast(4)
            lower.endsWith(".zip") -> name.dropLast(4)
            else -> name.substringBeforeLast(".")
        }
    }

    private fun resolveDisplayName(uri: Uri): String? {
        return try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) cursor.getString(idx) else null
                } else {
                    null
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun sanitizeFileName(name: String): String {
        return name.replace(Regex("[^a-zA-Z0-9._-]"), "_")
    }

    private fun inferVersion(fileName: String): String {
        val match = Regex("""(\d+\.\d+(?:\.\d+)?)""").find(fileName)
        return match?.groupValues?.get(1) ?: "local"
    }

    companion object {
        const val BUNDLED_WINLATOR_DIR = "winlator"
        private const val PREFS_NAME = "uniplayerplus_runtimes_prefs"
        private const val KEY_INSTALLED = "installed_runtimes_json"
        private const val KEY_BUNDLED_ROOTFS_INSTALLED = "bundled_rootfs_installed"
        private const val ERROR_NO_DATA = 232
    }
}
