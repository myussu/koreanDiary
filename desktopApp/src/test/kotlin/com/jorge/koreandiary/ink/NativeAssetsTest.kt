package com.jorge.koreandiary.ink

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class NativeAssetsTest {

    @Test
    fun reutilizaElMismoArchivoYLimpiaVersionesAnteriores() {
        val dir = Files.createTempDirectory("nativo-test").toFile()
        try {
            val v1Bytes = "binario-v1".toByteArray()
            val v1 = NativeAssets.extractBytes(v1Bytes, "diario_lapiz", "dll", dir)
            assertTrue(v1.isFile)
            assertArrayEquals(v1Bytes, v1.readBytes())
            val firstModified = v1.lastModified()

            // Segunda llamada con los mismos bytes reutiliza el archivo sin crear duplicados.
            val v1Again = NativeAssets.extractBytes(v1Bytes, "diario_lapiz", "dll", dir)
            assertEquals(v1, v1Again)
            assertEquals(firstModified, v1Again.lastModified())
            assertEquals(1, dir.listFiles()!!.size)

            // Si alguien borra la carpeta mientras la app corre, se vuelve a extraer al instante.
            assertTrue(v1.delete())
            val v1Restored = NativeAssets.extractBytes(v1Bytes, "diario_lapiz", "dll", dir)
            assertTrue(v1Restored.isFile)
            assertArrayEquals(v1Bytes, v1Restored.readBytes())

            // Una nueva versión escribe otro archivo con su hash y borra el anterior.
            val v2Bytes = "binario-v2-nuevo".toByteArray()
            val v2 = NativeAssets.extractBytes(v2Bytes, "diario_lapiz", "dll", dir)
            assertTrue(v2.isFile)
            assertArrayEquals(v2Bytes, v2.readBytes())
            assertFalse("Debe limpiar la versión anterior", v1.exists())
            assertEquals(listOf(v2.name), dir.listFiles()!!.map { it.name })
        } finally {
            dir.deleteRecursively()
        }
    }
}
