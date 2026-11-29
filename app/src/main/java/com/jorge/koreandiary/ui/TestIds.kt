package com.jorge.koreandiary.ui

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId

/**
 * Los `testTag` como `resource-id` dentro de un diálogo: es otra ventana y no hereda lo de la raíz
 * (F9 de las pruebas). Va en el contenido de cada diálogo que tenga etiquetas.
 */
@OptIn(ExperimentalComposeUiApi::class)
fun Modifier.testIds(): Modifier = semantics { testTagsAsResourceId = true }
