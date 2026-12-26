package com.jorge.koreandiary.desktop

import androidx.room3.Transactor
import androidx.room3.useReaderConnection
import androidx.room3.useWriterConnection
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteDriver
import com.jorge.koreandiary.data.db.AppDatabase
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap

/** Las conexiones de Room para leer; con la de escribir, las que [closeWhenIdle] espera. Son las que usa si no se le dice. */
internal const val READERS = 4

/**
 * El driver de SQLite que recuerda qué conexiones siguen abiertas: si una consulta se cancela justo mientras Room abre su
 * conexión, Room la pierde y su `close()` no la cierra.
 */
internal class TrackedDriver(private val driver: SQLiteDriver) : SQLiteDriver by driver {
    private val open: MutableSet<SQLiteConnection> = ConcurrentHashMap.newKeySet()

    override fun open(fileName: String): SQLiteConnection = Tracked(driver.open(fileName)).also { open += it }

    private inner class Tracked(private val connection: SQLiteConnection) : SQLiteConnection by connection {
        override fun close() {
            open -= this
            connection.close()
        }
    }

    fun serves(database: AppDatabase) {
        drivers[database] = this
    }

    fun closeForgotten() = open.toList().forEach { runCatching { it.close() } }

    companion object {
        private val drivers: MutableMap<AppDatabase, TrackedDriver> = Collections.synchronizedMap(WeakHashMap())
        fun of(database: AppDatabase): TrackedDriver? = drivers[database]
    }
}

/**
 * Cierra la base cuando ninguna consulta la está usando. `close()` no espera: con una a medias, en Windows el archivo
 * quedaba abierto (y no se podía importar una copia) y a veces se caía el programa (D-32). Toma todas las conexiones, así
 * que las consultas empezadas ya terminaron y las siguientes no entran. Si una tarda más de [timeoutMs], cierra igual.
 * Llamar cuando la interfaz ya soltó la base: sus consultas están canceladas y solo falta que acabe la que iba a medias.
 */
suspend fun AppDatabase.closeWhenIdle(timeoutMs: Long = 10_000L) = withContext(NonCancellable + Dispatchers.IO) {
    val taken = List(READERS + 1) { CompletableDeferred<Unit>() }
    val readersGo = CompletableDeferred<Unit>()
    val writerGoes = CompletableDeferred<Unit>()
    for ((i, mine) in taken.withIndex()) launch {
        fun hold(until: CompletableDeferred<Unit>): suspend (Transactor) -> Unit = {
            mine.complete(Unit)
            until.await()
        }
        // Si ya estaba cerrada, no hay nada que esperar.
        runCatching { if (i < READERS) useReaderConnection(hold(readersGo)) else useWriterConnection(hold(writerGoes)) }
        mine.complete(Unit)
    }
    try {
        val idle = withTimeoutOrNull(timeoutMs) { taken.awaitAll() } != null
        val closing = launch { close() }
        // Tras escribir, Room avisa a quien observa con la conexión de escribir, y close() espera ese aviso: hay que soltarla.
        withTimeoutOrNull(100) { closing.join() }
        writerGoes.complete(Unit)
        closing.join()
        if (idle) TrackedDriver.of(this@closeWhenIdle)?.closeForgotten()
    } finally {
        writerGoes.complete(Unit)
        readersGo.complete(Unit)
    }
}
