package com.jorge.koreandiary.desktop

import com.jorge.koreandiary.data.db.Word
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import kotlin.system.measureTimeMillis

/**
 * Cerrar la base mientras se consulta (D-32). Con `close()` a secas el archivo quedaba abierto en Windows, y esta misma
 * prueba hacía caer el programa en sqlite.
 */
class CloseDatabaseTest {

    private val dir = Files.createTempDirectory("kd-cierre").toFile()

    /** Lo que no se deja borrar sigue abierto (solo se nota en Windows). */
    private fun stillOpen(folder: File) = folder.walkBottomUp().filter { it.isFile && !it.delete() }.map { it.name }.toList()

    private fun words(count: Int): File = File(dir, "base.db").also { file ->
        val db = openDatabase(file)
        runBlocking {
            repeat(count) { db.studyDao().insertWord(Word(baseForm = "말$it", type = "sustantivo", source = "import")) }
            db.closeWhenIdle()
        }
    }

    @Test
    fun cerrarDuranteUnaConsultaSueltaElArchivoYGuardaTodo() {
        val base = words(1500)
        for (n in 0 until 40) {
            val folder = File(dir, "$n").apply { mkdirs() }
            val file = base.copyTo(File(folder, "korean_diary.db"))
            val db = openDatabase(file)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, _ -> })
            runBlocking {
                // Seis lecturas a la vez, una que escribe y una pantalla que observa. Como en la app, se cancelan y se cierra ya.
                val reads = List(6) { scope.launch { while (isActive) db.studyDao().allWords() } }
                val write = scope.launch { while (isActive) db.studyDao().insertWord(Word(baseForm = "새말", type = "sustantivo", source = "import")) }
                val watch = scope.launch { db.studyDao().observeWords().collect { } }
                // Desde el primer milisegundo: también mientras Room abre sus conexiones.
                delay(n.toLong())
                scope.cancel()
                db.closeWhenIdle()
                withTimeout(5_000) { (reads + write + watch).joinAll() }
            }
            val again = openDatabase(file)
            runBlocking {
                assertTrue("vuelta $n", again.studyDao().allWords().size >= 1500)
                again.closeWhenIdle()
            }
            assertEquals("vuelta $n", emptyList<String>(), stillOpen(folder))
        }
        dir.deleteRecursively()
    }

    @Test
    fun cerrarDosVecesNoEspera() {
        val db = openDatabase(File(dir, "dos.db"))
        val ms = measureTimeMillis {
            runBlocking {
                db.studyDao().allWords()
                db.closeWhenIdle()
                db.closeWhenIdle()
            }
        }
        assertTrue("tardó $ms ms", ms < 5_000)
        assertEquals(emptyList<String>(), stillOpen(dir))
    }
}
