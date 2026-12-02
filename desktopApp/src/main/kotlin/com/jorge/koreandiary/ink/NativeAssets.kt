package com.jorge.koreandiary.ink

import com.jorge.koreandiary.desktop.DesktopPaths
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * Extrae binarios nativos empaquetados (`/nativo/...`) a una carpeta fija con versión por hash
 * dentro de los datos de la app (`DesktopPaths.dataDir/nativo`), en lugar de crear archivos nuevos
 * en `%TEMP%` en cada arranque (en Windows una DLL cargada queda bloqueada y `deleteOnExit` falla).
 * Si la carpeta se limpia mientras el proceso corre, vuelve a extraer el binario automáticamente.
 */
internal object NativeAssets {
    private val resourceCache = ConcurrentHashMap<String, Pair<ByteArray, String>>()
    private val verifiedFiles = ConcurrentHashMap.newKeySet<String>()

    fun extract(
        resourcePath: String,
        stem: String,
        extension: String,
        missingMessage: String,
        cacheDir: File = File(DesktopPaths.dataDir, "nativo"),
    ): File {
        val (bytes, hash) = resourceCache.computeIfAbsent(resourcePath) { path ->
            val raw = requireNotNull(NativeAssets::class.java.getResourceAsStream(path)) { missingMessage }
                .use { it.readBytes() }
            raw to sha256Prefix(raw)
        }
        return extractBytes(bytes, stem, extension, cacheDir, precomputedHash = hash)
    }

    internal fun extractBytes(
        bytes: ByteArray,
        stem: String,
        extension: String,
        cacheDir: File,
        precomputedHash: String = sha256Prefix(bytes),
    ): File {
        cacheDir.mkdirs()
        val ext = extension.trimStart('.')
        val target = File(cacheDir, "$stem-$precomputedHash.$ext")
        val key = "${target.absolutePath}:$precomputedHash:${bytes.size}"
        if (target.isFile && target.length() == bytes.size.toLong() && key in verifiedFiles) {
            return target
        }
        if (!isMatchingFile(target, bytes, precomputedHash)) {
            val tmp = File(cacheDir, "$stem-$precomputedHash-${ProcessHandle.current().pid()}-${System.nanoTime()}.tmp")
            try {
                tmp.writeBytes(bytes)
                try {
                    Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                } catch (_: Exception) {
                    // Si otro proceso ya colocó el mismo archivo idéntico o el volumen no soporta ATOMIC_MOVE.
                    if (!isMatchingFile(target, bytes, precomputedHash)) {
                        Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
                    }
                }
            } finally {
                tmp.delete()
            }
        }
        verifiedFiles += key
        // Limpieza oportunista de versiones viejas: si otra instancia las tiene bloqueadas en Windows, se omiten.
        cacheDir.listFiles()?.forEach { f ->
            if (f != target && f.isFile && f.name.startsWith("$stem-") && f.name.endsWith(".$ext")) {
                runCatching { f.delete() }
            }
        }
        return target
    }

    private fun isMatchingFile(file: File, expected: ByteArray, expectedHash: String): Boolean =
        file.isFile && file.length() == expected.size.toLong() &&
            runCatching { sha256Prefix(file.readBytes()) == expectedHash }.getOrDefault(false)

    private fun sha256Prefix(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).take(8).joinToString("") { "%02x".format(it) }
}
