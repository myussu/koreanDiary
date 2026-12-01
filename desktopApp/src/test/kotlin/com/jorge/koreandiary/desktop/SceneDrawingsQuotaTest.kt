package com.jorge.koreandiary.desktop

import com.jorge.koreandiary.scene.SceneDrawings
import com.jorge.koreandiary.settings.ProviderId
import com.jorge.koreandiary.settings.SecretStore
import com.jorge.koreandiary.settings.SettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** C9: cuota de dibujos separada de Claude texto/explicaciones y reserva atómica bajo concurrencia. */
class SceneDrawingsQuotaTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun claudeTextReviewsAndExplanationsDoNotConsumeSceneDrawingQuota() = runBlocking {
        assertNotEquals(ProviderId.CLAUDE, SceneDrawings.USAGE)
        val dir = tmp.newFolder("data")
        val settings = SettingsStore(dir)
        val secrets = SecretStore(dir)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val drawings = SceneDrawings(
                filesDir = File(dir, "files"),
                scope = scope,
                settings = settings,
                secrets = secrets,
                factoryFiles = { emptyList() },
                readFactory = { "" },
            )
            // 15 revisiones/explicaciones con Claude no deben consumir ni un cupo de los 12 dibujos diarios.
            repeat(15) { settings.registerUse(ProviderId.CLAUDE) }
            assertEquals(15, settings.usageToday(ProviderId.CLAUDE))
            assertEquals(0, drawings.usedToday())

            // 16 reservas en paralelo: solo deben pasar exactamente DAILY_LIMIT (12).
            val results = (1..16).map {
                async { runCatching { drawings.reserveDailyQuota() }.isSuccess }
            }.awaitAll()
            assertEquals(SceneDrawings.DAILY_LIMIT, results.count { it })
            assertEquals(4, results.count { !it })

            // Liberar todas registrando uso en 12 y comprobar que la cuota de Claude texto sigue en 15.
            repeat(SceneDrawings.DAILY_LIMIT) { drawings.releaseDailyQuota(billed = true) }
            assertEquals(SceneDrawings.DAILY_LIMIT, drawings.usedToday())
            assertEquals(15, settings.usageToday(ProviderId.CLAUDE))
        } finally {
            scope.coroutineContext[Job]?.cancel()
        }
    }
}
