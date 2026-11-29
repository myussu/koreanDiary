package com.jorge.koreandiary.ui.page

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.*
import com.jorge.koreandiary.scene.SceneMaterial
import com.jorge.koreandiary.scene.SceneShaders
import org.jetbrains.skia.ImageFilter
import org.jetbrains.skia.RuntimeEffect
import org.jetbrains.skia.RuntimeShaderBuilder
import java.awt.Toolkit

internal const val sceneShadersAvailable = true
@Composable internal fun sceneMotionEnabled(): Boolean = remember {
    Toolkit.getDefaultToolkit().getDesktopProperty("win.animation") != false
}

internal fun watercolorEffect(dark: Boolean): RenderEffect? = runCatching {
    RuntimeEffect.makeForShader(SceneShaders.source(SceneMaterial.WATERCOLOR)).use { effect ->
        RuntimeShaderBuilder(effect).use { builder ->
            builder.uniform("uAlpha", ART_OPACITY)
            builder.uniform("uDark", if (dark) 1f else 0f)
            ImageFilter.makeRuntimeShader(builder, "content", null).asComposeRenderEffect()
        }
    }
}.getOrNull()

internal class MoodShader private constructor(private val builder: RuntimeShaderBuilder) {
    val brush get() = ShaderBrush(builder.makeShader().asComposeShader())
    fun set(w: Float, h: Float, edge: Float, time: Float, alpha: Float, kind: Int,
            dark: Boolean, intensity: Float, speed: Float, color: Color, color2: Color) {
        builder.uniform("uSize", w, h)
        builder.uniform("uEdge", edge)
        builder.uniform("uTime", time)
        builder.uniform("uAlpha", alpha)
        builder.uniform("uKind", kind.toFloat())
        builder.uniform("uDark", if (dark) 1f else 0f)
        builder.uniform("uParam", intensity, speed, 0f, 0f)
        builder.uniform("uColor", color.red, color.green, color.blue, color.alpha)
        builder.uniform("uColor2", color2.red, color2.green, color2.blue, color2.alpha)
    }
    companion object {
        fun create(): MoodShader? = runCatching {
            RuntimeEffect.makeForShader(SceneShaders.source(SceneMaterial.MOOD)).use { MoodShader(RuntimeShaderBuilder(it)) }
        }.getOrNull()
    }
}
