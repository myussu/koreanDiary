package com.jorge.koreandiary.voice

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build

/**
 * Micrófono de los audífonos Bluetooth, solo mientras se usa (las pausas de Escuchar). Usar el
 * micrófono pasa los audífonos al modo llamada, que suena peor; por eso se suelta apenas sigue la
 * narración y el audio vuelve a la calidad normal. Android 12 o más nuevo (`setCommunicationDevice`);
 * en versiones anteriores sigue el micrófono del celular.
 */
class HeadsetMic(context: Context) {
    private val audio = context.getSystemService(AudioManager::class.java)
    private var routed = false
    private var previousMode: Int? = null

    /** Audífonos Bluetooth con micrófono conectados, o null. */
    fun device(): AudioDeviceInfo? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || audio == null) return null
        return audio.availableCommunicationDevices.firstOrNull { it.type in TYPES }
    }

    /** Pasa el micrófono a los audífonos. Devuelve si se pudo; si no, se usa el del celular. */
    fun route(): Boolean {
        if (routed) return true
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || audio == null) return false
        val target = device() ?: return false
        val prior = runCatching { audio.mode }.getOrNull()
        // Muchos HAL de Android 12+ exigen MODE_IN_COMMUNICATION junto con MODIFY_AUDIO_SETTINGS
        // para activar realmente el micrófono HFP/LE Audio de los audífonos.
        runCatching { audio.mode = AudioManager.MODE_IN_COMMUNICATION }
        routed = runCatching { audio.setCommunicationDevice(target) }.getOrDefault(false)
        if (routed) {
            previousMode = prior
        } else {
            runCatching { audio.mode = prior ?: AudioManager.MODE_NORMAL }
        }
        return routed
    }

    /** Devuelve los audífonos a la calidad normal para la narración. */
    fun release() {
        if (!routed) return
        routed = false
        val restore = previousMode ?: AudioManager.MODE_NORMAL
        previousMode = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) runCatching { audio?.clearCommunicationDevice() }
        runCatching { audio?.mode = restore }
    }

    private companion object {
        /** Audífonos clásicos (HFP) y los nuevos de LE Audio. */
        val TYPES = setOf(AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_HEADSET)
    }
}
