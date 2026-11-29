package com.jorge.koreandiary

import com.jorge.koreandiary.sync.*
import com.sun.net.httpserver.HttpServer
import org.junit.Assert.*
import org.junit.Test
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets.ISO_8859_1

class DriveHttpTest {
    @Test fun privateMultipartAndIncrementalDownloadsRoundTrip() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        var payload = ByteArray(0)
        val requests = mutableListOf<String>()
        val errors = mutableListOf<Throwable>()
        server.createContext("/") { http ->
            try {
                assertEquals("Bearer local-test", http.requestHeaders.getFirst("Authorization"))
                requests += http.requestURI.toString()
                fun json(body: String) = body.encodeToByteArray()
                val response = when (http.requestURI.path) {
                    "/about" -> json("""{"user":{"permissionId":"owner","emailAddress":"test@example.org"}}""")
                    "/changes/startPageToken" -> json("""{"startPageToken":"10"}""")
                    "/files" -> json("""{"nextPageToken":"page+2","files":[{"id":"a","name":"kstudy-v1-a.gz"},{"id":"skip","name":"otro"}]}""")
                    "/changes" -> json("""{"newStartPageToken":"12","changes":[{"file":{"id":"a","name":"kstudy-v1-a.gz"}},{"removed":true}]}""")
                    "/upload" -> {
                        assertEquals("POST", http.requestMethod)
                        val boundary = http.requestHeaders.getFirst("Content-Type").substringAfter("boundary=")
                        val raw = http.requestBody.use { it.readBytes() }.toString(ISO_8859_1)
                        assertTrue(raw.contains("\"appDataFolder\""))
                        assertTrue(raw.contains("kstudy-v1-"))
                        payload = raw.substringAfter("Content-Type: application/gzip\r\n\r\n")
                            .substringBefore("\r\n--$boundary--").toByteArray(ISO_8859_1)
                        json("""{"id":"a"}""")
                    }
                    "/files/a" -> payload
                    else -> error("ruta inesperada")
                }
                http.sendResponseHeaders(200, response.size.toLong())
                http.responseBody.use { it.write(response) }
            } catch (e: Throwable) {
                errors += e
                http.sendResponseHeaders(500, -1)
            } finally { http.close() }
        }
        server.start()
        try {
            val root = "http://127.0.0.1:" + server.address.port
            val drive = GoogleStudyDrive("local-test", root, "$root/upload")
            val batch = listOf(StudyEdit("word/먹다", """["verbo","comer"]""", 7, "phone"), StudyEdit("word/옛", null, 8, "desktop"))
            assertEquals("owner", drive.user().id)
            assertEquals("10", drive.startCursor())
            assertEquals(DrivePage(listOf("a"), "page+2"), drive.files("page+1"))
            assertEquals(DrivePage(listOf("a"), null, "12"), drive.changes("10"))
            drive.upload(batch)
            assertEquals(batch, drive.read("a"))
            assertTrue(requests.any { it.contains("pageToken=page%2B1") && it.contains("spaces=appDataFolder") })
            assertTrue(requests.any { it.contains("uploadType=multipart") })
            assertTrue(errors.toString(), errors.isEmpty())
        } finally { server.stop(0) }
    }
}
