package com.jorge.koreandiary.ui

import androidx.compose.foundation.background
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import com.jorge.koreandiary.AppContainer
import com.jorge.koreandiary.voice.KoreanSpeech

internal val LocalDiaryContainer = staticCompositionLocalOf<AppContainer> { error("Falta el diario abierto") }
@Composable internal fun currentDiaryContainer() = LocalDiaryContainer.current
fun Modifier.testIds() = this
fun Modifier.paperBackground(style: PaperStyle) = background(style.background)
@Composable fun rememberKoreanVoice(): KoreanSpeech {
    val voice = remember { KoreanSpeech() }
    DisposableEffect(voice) { onDispose(voice::release) }
    return voice
}
