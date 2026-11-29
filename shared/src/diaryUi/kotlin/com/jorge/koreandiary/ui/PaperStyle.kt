package com.jorge.koreandiary.ui

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import com.jorge.koreandiary.settings.DarkPaper

enum class PaperTexture { NONE, CALLIGRAPHY }

/** Colores del lienzo. Van aparte del tema porque el papel tiene su propia identidad. */
@Immutable
data class PaperStyle(
    val background: Color,
    val line: Color,
    val ink: Color,
    /** Sombreado de la zona ya revisada. */
    val reviewedTint: Color,
    val texture: PaperTexture = PaperTexture.NONE,
)

val LightPaper = PaperStyle(
    background = Color(0xFFFFFDF7),
    line = Color(0xFFC9D2DF),
    ink = Color(0xFF1A1A2E),
    reviewedTint = Color(0x10000000),
)

/** Papel negro de caligrafía: negro cálido, fibras sutiles, líneas ocres y tinta marfil. */
val CalligraphyPaper = PaperStyle(
    background = Color(0xFF15120E),
    line = Color(0x806B5536),
    ink = Color(0xFFEFE7D6),
    reviewedTint = Color(0x12EFE7D6),
    texture = PaperTexture.CALLIGRAPHY,
)

/** Negro puro para AMOLED: los píxeles negros quedan apagados. */
val PureBlackPaper = PaperStyle(
    background = Color(0xFF000000),
    line = Color(0xFF262626),
    ink = Color(0xFFFFFFFF),
    reviewedTint = Color(0x14FFFFFF),
)

fun paperFor(dark: Boolean, darkPaper: String): PaperStyle = when {
    !dark -> LightPaper
    darkPaper == DarkPaper.PURE_BLACK -> PureBlackPaper
    else -> CalligraphyPaper
}

val LocalPaperStyle = staticCompositionLocalOf { LightPaper }
