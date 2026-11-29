package com.jorge.koreandiary.ui.page

import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.jorge.koreandiary.scene.SceneImages

@Composable
fun SceneImageBackground(images: SceneImages, pageId: Long, dark: Boolean, modifier: Modifier = Modifier) {
    val version by images.version.collectAsStateWithLifecycle()
    val bitmap by produceState<ImageBitmap?>(null, pageId, version) { value = images.full(pageId, 1600) }
    val b = bitmap ?: return
    Image(
        b,
        contentDescription = null,
        contentScale = ContentScale.Crop,
        alpha = if (dark) 0.18f else 0.14f,
        modifier = modifier.fillMaxSize(),
    )
}

/** Miniatura de la escena (lista de escenas y la ventana de la imagen); nada si no tiene. */
@Composable
fun SceneThumb(images: SceneImages, pageId: Long, width: Dp = 48.dp, height: Dp = 72.dp) {
    val version by images.version.collectAsStateWithLifecycle()
    val thumb by produceState<ImageBitmap?>(null, pageId, version) { value = images.thumbnail(pageId) }
    val t = thumb ?: return
    Image(
        t,
        contentDescription = "Imagen de la escena",
        contentScale = ContentScale.Crop,
        modifier = Modifier.size(width, height).border(1.dp, MaterialTheme.colorScheme.outlineVariant),
    )
}
