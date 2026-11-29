package com.jorge.koreandiary.ui.page

import android.graphics.RuntimeShader
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.LocalContext
import com.jorge.koreandiary.scene.SceneMaterial
import com.jorge.koreandiary.scene.SceneShaders

@get:androidx.annotation.ChecksSdkIntAtLeast(api = 33)
internal val sceneShadersAvailable get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

@Composable
internal fun sceneMotionEnabled(): Boolean {
    val context = LocalContext.current
    return remember { Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f }
}

/** El filtro de acuarela como efecto de capa; null si no compila en este celular. */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
internal fun watercolorEffect(dark: Boolean): RenderEffect? = try {
    val shader = RuntimeShader(SceneShaders.source(SceneMaterial.WATERCOLOR))
    runCatching { shader.setFloatUniform("uAlpha", ART_OPACITY) }
    runCatching { shader.setFloatUniform("uDark", if (dark) 1f else 0f) }
    android.graphics.RenderEffect.createRuntimeShaderEffect(shader, "content").asComposeRenderEffect()
} catch (e: RuntimeException) {
    Log.w("SceneVignette", "No compiló el filtro de acuarela; los dibujos van sin filtro.", e)
    null
}

/** El sombreador del tono, su pincel y los uniformes que este celular no reconoce (se saltan). */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
internal class MoodShader private constructor(val shader: RuntimeShader) {
    val brush = ShaderBrush(shader)
    private val missing = HashSet<String>()

    private inline fun safe(name: String, set: () -> Unit) {
        if (name in missing) return
        try {
            set()
        } catch (e: IllegalArgumentException) {
            missing += name
        }
    }

    fun set(
        w: Float, h: Float, edge: Float, time: Float, alpha: Float, kind: Int,
        dark: Boolean, intensity: Float, speed: Float, color: Color, color2: Color,
    ) {
        safe("uSize") { shader.setFloatUniform("uSize", w, h) }
        safe("uEdge") { shader.setFloatUniform("uEdge", edge) }
        safe("uTime") { shader.setFloatUniform("uTime", time) }
        safe("uAlpha") { shader.setFloatUniform("uAlpha", alpha) }
        safe("uKind") { shader.setFloatUniform("uKind", kind.toFloat()) }
        safe("uDark") { shader.setFloatUniform("uDark", if (dark) 1f else 0f) }
        safe("uParam") { shader.setFloatUniform("uParam", intensity, speed, 0f, 0f) }
        safe("uColor") { shader.setColorUniform("uColor", color.toArgb()) }
        safe("uColor2") { shader.setColorUniform("uColor2", color2.toArgb()) }
    }

    companion object {
        fun create(): MoodShader? = try {
            MoodShader(RuntimeShader(SceneShaders.source(SceneMaterial.MOOD)))
        } catch (e: RuntimeException) {
            Log.w("SceneVignette", "No compiló el sombreador del tono; uso un degradado.", e)
            null
        }
    }
}
