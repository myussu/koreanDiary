package com.jorge.koreandiary.scene

import androidx.compose.ui.graphics.toComposeImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import org.jetbrains.skia.Image
import java.io.File

class SceneImages(files: File) {
    private val dir = File(files, "scene_images")
    val version = MutableStateFlow(0)
    fun file(id: Long) = File(dir, "$id.jpg")
    private fun thumb(id: Long) = File(dir, "${id}_t.jpg")
    suspend fun thumbnail(id: Long) = bitmap(thumb(id).takeIf(File::isFile) ?: file(id))
    suspend fun full(id: Long, maxSide: Int) = bitmap(file(id))
    private suspend fun bitmap(file: File) = withContext(Dispatchers.IO) {
        if (file.isFile) runCatching { Image.makeFromEncoded(file.readBytes()).use { it.toComposeImageBitmap() } }.getOrNull() else null
    }
    fun delete(id: Long) {
        file(id).delete()
        thumb(id).delete()
        version.update { it + 1 }
    }
}
