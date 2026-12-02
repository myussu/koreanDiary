package com.jorge.koreandiary.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KoreanSpeechTest {

    private class FakeTts : TtsHandle {
        var configured = false
        val spoken = mutableListOf<String>()
        var stopped = 0
        var shutdowns = 0

        override fun configureKorean() {
            configured = true
        }
        override fun speak(text: String) {
            spoken += text
        }
        override fun stop() {
            stopped++
        }
        override fun shutdown() {
            shutdowns++
        }
    }

    @Test
    fun releaseAntesDeOnInitLimpiaPendienteYNoHabla() {
        var callback: ((Boolean) -> Unit)? = null
        val engine = FakeTts()
        val coordinator = TtsCoordinator { onInit ->
            callback = onInit
            engine
        }

        coordinator.say("안녕하세요")
        coordinator.release()
        assertEquals(1, engine.shutdowns)

        // El callback llega tarde tras release(): no debe configurar ni hablar lo pendiente.
        callback!!.invoke(true)
        assertFalse(engine.configured)
        assertTrue(engine.spoken.isEmpty())

        // Llamadas posteriores a release() no crean un nuevo motor.
        var createdAgain = false
        val coordinator2 = TtsCoordinator { onInit ->
            createdAgain = true
            onInit(true)
            FakeTts()
        }
        coordinator2.release()
        coordinator2.say("테스트")
        assertFalse(createdAgain)
    }

    @Test
    fun callbackSincronoDentroDelConstructorHablaYConfiguraCoreano() {
        val engine = FakeTts()
        val coordinator = TtsCoordinator { onInit ->
            onInit(true)
            engine
        }

        coordinator.say("반갑습니다")
        assertTrue(engine.configured)
        assertEquals(listOf("반갑습니다"), engine.spoken)

        coordinator.say("고맙습니다")
        assertEquals(listOf("반갑습니다", "고맙습니다"), engine.spoken)
        coordinator.release()
        assertEquals(1, engine.shutdowns)
    }

    @Test
    fun falloDeInicializacionApagaMotorYPermiteReintentarLuego() {
        val engines = mutableListOf<FakeTts>()
        val callbacks = mutableListOf<(Boolean) -> Unit>()
        val coordinator = TtsCoordinator { onInit ->
            FakeTts().also {
                engines += it
                callbacks += onInit
            }
        }

        coordinator.say("첫 번째")
        callbacks[0](false)
        assertEquals(1, engines[0].shutdowns)
        assertTrue(engines[0].spoken.isEmpty())

        coordinator.say("두 번째")
        assertEquals(2, engines.size)
        callbacks[1](true)
        assertEquals(listOf("두 번째"), engines[1].spoken)
    }
}
