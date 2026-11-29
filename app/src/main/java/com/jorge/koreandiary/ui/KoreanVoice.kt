package com.jorge.koreandiary.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.jorge.koreandiary.dictionary.DictionaryExtras
import com.jorge.koreandiary.voice.KoreanSpeech

/**
 * La voz coreana del celular para «Escuchar» una palabra o una oración, sin internet ni IA. Se
 * prende la primera vez que se pide y se suelta al salir de la pantalla.
 */
@Composable
fun rememberKoreanVoice(): KoreanSpeech {
    val context = LocalContext.current.applicationContext
    val voice = remember { KoreanSpeech(context) }
    DisposableEffect(voice) { onDispose { voice.release() } }
    return voice
}
