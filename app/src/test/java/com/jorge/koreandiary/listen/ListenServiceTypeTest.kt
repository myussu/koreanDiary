package com.jorge.koreandiary.listen

import android.content.pm.ServiceInfo
import android.os.Build
import org.junit.Assert.assertEquals
import org.junit.Test

class ListenServiceTypeTest {

    @Test
    fun enAndroid11OMasIncluyeMicrofonoSoloConSesionActivaYPermiso() {
        val both = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        assertEquals(both, ListenService.foregroundServiceTypes(Build.VERSION_CODES.UPSIDE_DOWN_CAKE, active = true, hasMicPermission = true))
        assertEquals(
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
            ListenService.foregroundServiceTypes(Build.VERSION_CODES.UPSIDE_DOWN_CAKE, active = true, hasMicPermission = false),
        )
        assertEquals(
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
            ListenService.foregroundServiceTypes(Build.VERSION_CODES.UPSIDE_DOWN_CAKE, active = false, hasMicPermission = true),
        )
    }

    @Test
    fun enAndroid10SoloUsaMediaPlaybackYAntesCero() {
        assertEquals(
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
            ListenService.foregroundServiceTypes(Build.VERSION_CODES.Q, active = true, hasMicPermission = true),
        )
        assertEquals(0, ListenService.foregroundServiceTypes(Build.VERSION_CODES.P, active = true, hasMicPermission = true))
    }
}
