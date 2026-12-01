package com.jorge.koreandiary.desktop

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** La app de Windows se actualiza sola desde el release "escritorio" (pedido por Jorge el 2026-12-01). */
class DesktopUpdaterTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun sha256(file: File) = MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }

    private fun zip(file: File, entries: Map<String, String>) {
        ZipOutputStream(file.outputStream()).use { out ->
            entries.forEach { (name, text) ->
                out.putNextEntry(ZipEntry(name))
                out.write(text.toByteArray())
                out.closeEntry()
            }
        }
    }

    @Test
    fun theReleaseSaysWhichVersionAndWhereTheZipIs() {
        val sha = "a".repeat(64)
        val r = DesktopRelease.parse(
            "﻿{\"versionCode\": 140, \"versionName\": \"1.0.140\", \"sha256\": \"${sha.uppercase()}\", \"notes\": \"Workbook\"}",
            "https://github.com/myussu/koreanDiary/releases/download/escritorio/",
        )
        assertEquals(140, r.versionCode)
        assertEquals(sha, r.sha256)
        assertEquals("https://github.com/myussu/koreanDiary/releases/download/escritorio/KoreanDiary-windows.zip", r.zipUrl)
        assertEquals("Workbook", r.notes)
        // Sin la suma no se instala nada.
        assertTrue(runCatching { DesktopRelease.parse("{\"versionCode\": 140}", "x") }.isFailure)
    }

    @Test
    fun theZipIsKeptOnlyIfItsShaMatches() = runBlocking {
        val feed = tmp.newFolder("release")
        val zipFile = File(feed, DesktopRelease.ZIP_NAME)
        zip(zipFile, mapOf("KoreanDiary/KoreanDiary.exe" to "nuevo"))
        File(feed, "version.json").writeText("{\"versionCode\": 999, \"sha256\": \"${sha256(zipFile)}\"}")

        val release = DesktopUpdater.fetchRelease(File(feed, "version.json").toURI().toString())
        assertEquals(999, release.versionCode)
        val dir = tmp.newFolder("update")
        val progress = mutableListOf<Int>()
        val got = DesktopUpdater.downloadVerified(release, dir) { progress += it }
        assertEquals(sha256(zipFile), sha256(got))
        assertEquals(100, progress.last())

        // Un ZIP que no coincide (cortado o cambiado) se borra y no queda nada para instalar.
        val bad = release.copy(sha256 = "0".repeat(64))
        assertTrue(runCatching { DesktopUpdater.downloadVerified(bad, dir) }.exceptionOrNull() is IOException)
        assertTrue(dir.listFiles().orEmpty().none { it.name.endsWith(".zip") || it.name.endsWith(".part") })
    }

    @Test
    fun theScriptReplacesTheProgramAndKeepsTheRest() {
        assumeTrue(System.getProperty("os.name").startsWith("Windows"))
        // La carpeta del programa como queda al descomprimir el ZIP, más un archivo tuyo.
        val target = tmp.newFolder("KoreanDiary")
        File(target, "KoreanDiary.exe").writeText("viejo")
        File(target, "app").mkdirs()
        File(target, "app/viejo.jar").writeText("viejo")
        File(target, "runtime/bin").mkdirs()
        File(target, "runtime/bin/jvm.dll").writeText("viejo")
        File(target, "notas.txt").writeText("mío")
        val zipFile = tmp.newFile("KoreanDiary-200.zip")
        zip(zipFile, mapOf(
            "KoreanDiary/KoreanDiary.exe" to "nuevo",
            "KoreanDiary/app/nuevo.jar" to "nuevo",
            "KoreanDiary/runtime/bin/jvm.dll" to "nuevo",
        ))
        val script = tmp.newFile("actualizar.ps1").apply { writeBytes(DesktopUpdaterTest::class.java.getResourceAsStream("/actualizar.ps1")!!.readBytes()) }
        val log = File(tmp.root, "actualizar.log")
        // Un proceso que ya terminó: el script no espera a nadie.
        val gone = ProcessBuilder("cmd", "/c", "exit").start().apply { waitFor() }.pid()

        val command = DesktopUpdater.installerCommand(script, gone, zipFile, File(target, "KoreanDiary.exe"), log, restart = false)
        val process = ProcessBuilder(command).redirectErrorStream(true).start()
        assertTrue("El script no terminó", process.waitFor(3, TimeUnit.MINUTES))

        assertTrue(log.readText(), log.readLines().last().endsWith("Actualizada."))
        assertEquals("nuevo", File(target, "KoreanDiary.exe").readText())
        assertTrue(File(target, "app/nuevo.jar").isFile)
        assertFalse(File(target, "app/viejo.jar").exists())
        assertEquals("nuevo", File(target, "runtime/bin/jvm.dll").readText())
        assertEquals("mío", File(target, "notas.txt").readText())
        // No quedan las carpetas de trabajo ni el ZIP.
        assertTrue(target.listFiles().orEmpty().none { it.name.startsWith(".nueva-") || it.name.startsWith(".anterior-") })
        assertFalse(zipFile.exists())
    }

    @Test
    fun aBrokenZipLeavesTheOldVersion() {
        assumeTrue(System.getProperty("os.name").startsWith("Windows"))
        val target = tmp.newFolder("KoreanDiary")
        File(target, "KoreanDiary.exe").writeText("viejo")
        File(target, "app").mkdirs()
        File(target, "app/viejo.jar").writeText("viejo")
        val zipFile = tmp.newFile("KoreanDiary-201.zip")
        zip(zipFile, mapOf("otra-cosa/leeme.txt" to "no es la app"))
        val script = tmp.newFile("actualizar.ps1").apply { writeBytes(DesktopUpdaterTest::class.java.getResourceAsStream("/actualizar.ps1")!!.readBytes()) }
        val log = File(tmp.root, "actualizar.log")
        val gone = ProcessBuilder("cmd", "/c", "exit").start().apply { waitFor() }.pid()

        val process = ProcessBuilder(DesktopUpdater.installerCommand(script, gone, zipFile, File(target, "KoreanDiary.exe"), log, restart = false))
            .redirectErrorStream(true).start()
        assertTrue(process.waitFor(3, TimeUnit.MINUTES))

        assertTrue(log.readText(), log.readLines().last().contains("Error"))
        assertEquals("viejo", File(target, "KoreanDiary.exe").readText())
        assertTrue(File(target, "app/viejo.jar").isFile)
        // C6: tampoco debe quedar .nueva-* fugada al fallar.
        assertTrue(target.listFiles().orEmpty().none { it.name.startsWith(".nueva-") })
    }

    @Test
    fun releaseValidationRejectsInvalidShaAndPathTraversalZip() {
        val sha = "a".repeat(64)
        // SHA no hexadecimal de 64 caracteres debe rechazarse.
        assertTrue(runCatching { DesktopRelease.parse("{\"versionCode\": 140, \"sha256\": \"${"z".repeat(64)}\"}", "https://x") }.isFailure)
        // Ruta con traversal o subdirectorios en `zip` debe rechazarse.
        assertTrue(runCatching { DesktopRelease.parse("{\"versionCode\": 140, \"sha256\": \"$sha\", \"zip\": \"../evil.zip\"}", "https://x") }.isFailure)
        assertTrue(runCatching { DesktopRelease.parse("{\"versionCode\": 140, \"sha256\": \"$sha\", \"zip\": \"sub/app.zip\"}", "https://x") }.isFailure)
        val ok = DesktopRelease.parse("{\"versionCode\": 140, \"sha256\": \"$sha\", \"zip\": \"KoreanDiary-140.zip\"}", "https://x")
        assertEquals("https://x/KoreanDiary-140.zip", ok.zipUrl)
    }

    @Test
    fun theScriptHandlesBracketsInTargetPathAndRejectsZipSlip() {
        assumeTrue(System.getProperty("os.name").startsWith("Windows"))
        val target = tmp.newFolder("KoreanDiary [1]")
        File(target, "KoreanDiary.exe").writeText("viejo")
        val script = tmp.newFile("actualizar-corchetes.ps1").apply {
            writeBytes(DesktopUpdaterTest::class.java.getResourceAsStream("/actualizar.ps1")!!.readBytes())
        }
        val log = File(tmp.root, "actualizar-corchetes.log")
        val gone = ProcessBuilder("cmd", "/c", "exit").start().apply { waitFor() }.pid()

        // Primero probamos un ZIP con ZipSlip: debe abortar sin tocar nada y limpiar .nueva-*.
        val slipZip = tmp.newFile("slip.zip")
        zip(slipZip, mapOf("../escape.txt" to "malo", "KoreanDiary/KoreanDiary.exe" to "malo"))
        val p1 = ProcessBuilder(DesktopUpdater.installerCommand(script, gone, slipZip, File(target, "KoreanDiary.exe"), log, restart = false))
            .redirectErrorStream(true).start()
        assertTrue(p1.waitFor(2, TimeUnit.MINUTES))
        assertEquals("viejo", File(target, "KoreanDiary.exe").readText())
        assertFalse(File(target.parentFile, "escape.txt").exists())
        assertTrue(target.listFiles().orEmpty().none { it.name.startsWith(".nueva-") })

        // Ahora un ZIP válido sobre una ruta con '[' y ']'.
        val goodZip = tmp.newFile("good.zip")
        zip(goodZip, mapOf("KoreanDiary/KoreanDiary.exe" to "nuevo-corchetes"))
        val p2 = ProcessBuilder(DesktopUpdater.installerCommand(script, gone, goodZip, File(target, "KoreanDiary.exe"), log, restart = false))
            .redirectErrorStream(true).start()
        assertTrue(p2.waitFor(2, TimeUnit.MINUTES))
        assertTrue(log.readText(), log.readLines().last().endsWith("Actualizada."))
        assertEquals("nuevo-corchetes", File(target, "KoreanDiary.exe").readText())
    }

    @Test
    fun theScriptAbortsWithoutKillingOrModifyingIfAppDoesNotExitInTime() {
        assumeTrue(System.getProperty("os.name").startsWith("Windows"))
        val target = tmp.newFolder("KoreanDiary-timeout")
        File(target, "KoreanDiary.exe").writeText("viejo")
        val goodZip = tmp.newFile("timeout.zip")
        zip(goodZip, mapOf("KoreanDiary/KoreanDiary.exe" to "nuevo"))
        val script = tmp.newFile("actualizar-timeout.ps1").apply {
            writeBytes(DesktopUpdaterTest::class.java.getResourceAsStream("/actualizar.ps1")!!.readBytes())
        }
        val log = File(tmp.root, "actualizar-timeout.log")
        // Un proceso que sigue vivo más allá de WaitTimeoutSec=1: el script debe abortar sin matarlo ni tocar archivos.
        val sleeper = ProcessBuilder("powershell.exe", "-NoProfile", "-Command", "Start-Sleep -Seconds 15").start()
        try {
            val cmd = DesktopUpdater.installerCommand(script, sleeper.pid(), goodZip, File(target, "KoreanDiary.exe"), log, restart = false) +
                listOf("-WaitTimeoutSec", "1")
            val proc = ProcessBuilder(cmd).redirectErrorStream(true).start()
            assertTrue(proc.waitFor(1, TimeUnit.MINUTES))
            assertTrue("el proceso no debe haberse matado a la fuerza", sleeper.isAlive)
            assertEquals("viejo", File(target, "KoreanDiary.exe").readText())
            assertTrue(log.readText(), log.readLines().last().contains("Error"))
        } finally {
            sleeper.destroyForcibly()
        }
    }
}
