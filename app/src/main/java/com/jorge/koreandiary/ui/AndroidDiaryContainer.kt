package com.jorge.koreandiary.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import com.jorge.koreandiary.KoreanDiaryApp

@Composable
internal fun currentDiaryContainer() = (LocalContext.current.applicationContext as KoreanDiaryApp).container
