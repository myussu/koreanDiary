package com.jorge.koreandiary.ink

import androidx.compose.ui.input.pointer.PointerType
import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer
import java.awt.Canvas
import java.awt.Component
import java.awt.Container
import java.awt.Window
import java.nio.file.Files

private interface PenApi : Library {
    fun diario_observar_lapiz(hwnd: Pointer): Int
    fun diario_muestra_lapiz(age_ms: Int): Int
}

object WindowsPen {
    private var active: PenApi? = null
    private val library by lazy {
        val dll = Files.createTempFile("KoreanDiary-lapiz-", ".dll").toFile().apply { deleteOnExit() }
        requireNotNull(javaClass.getResourceAsStream("/nativo/diario_lapiz.dll")).use { input -> dll.outputStream().use(input::copyTo) }
        Native.load(dll.absolutePath, PenApi::class.java)
    }

    fun attach(window: Window): Boolean {
        if (!System.getProperty("os.name").startsWith("Windows") || !window.isDisplayable) return false
        fun surfaces(c: Component): List<Component> = when (c) {
            is Canvas -> listOf(c)
            is Container -> c.components.flatMap(::surfaces)
            else -> emptyList()
        }
        val targets = surfaces(window).filter { it.isDisplayable } + window
        var attached = false
        for (target in targets) {
            runCatching {
                if (library.diario_observar_lapiz(Native.getComponentPointer(target)) != 0) {
                    active = library
                    attached = true
                }
            }
        }
        return attached
    }

    internal fun sample(whenMs: Long): Int {
        val age = (System.currentTimeMillis() - whenMs).takeIf { it in 0..2000 }?.toInt() ?: 0
        return active?.diario_muestra_lapiz(age) ?: -1
    }
}

internal fun nativePenSample(type: PointerType, time: Long): Int =
    if (type == PointerType.Mouse) WindowsPen.sample(time) else -1
