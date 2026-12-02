package com.jorge.koreandiary.sync

import com.jorge.koreandiary.ai.optText
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder
import java.util.UUID
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/** Implementación Drive v3. Cada POST crea un lote nuevo en el espacio privado de la app. */
class GoogleStudyDrive internal constructor(private val accessToken: String, private val api: String, private val uploadUrl: String) : StudyDrive {
    constructor(accessToken: String) : this(accessToken, "https://www.googleapis.com/drive/v3", "https://www.googleapis.com/upload/drive/v3/files")
    companion object {
        const val SCOPE = "https://www.googleapis.com/auth/drive.appdata"
        private const val PREFIX = "kstudy-v1-"
        private const val MAX_BATCH = 16 * 1024 * 1024
    }

    private fun param(value: String) = URLEncoder.encode(value, "UTF-8")

    private fun request(url: String, body: ByteArray? = null, contentType: String? = null): ByteArray {
        val c = URI(url).toURL().openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 15_000
            c.readTimeout = 35_000
            c.instanceFollowRedirects = false
            c.setRequestProperty("Authorization", "Bearer $accessToken")
            if (body != null) {
                c.requestMethod = "POST"
                c.doOutput = true
                c.setRequestProperty("Content-Type", contentType)
                c.setFixedLengthStreamingMode(body.size)
                c.outputStream.use { it.write(body) }
            }
            val status = c.responseCode
            if (status !in 200..299) {
                val message = when (status) {
                    401 -> "El permiso de Google venció. Vuelve a conectar tu cuenta."
                    403 -> "Google denegó el acceso. Comprueba la API de Drive, el permiso y la cuota del proyecto."
                    429 -> "Drive está ocupado. La app volverá a intentarlo."
                    else -> "Google Drive devolvió HTTP $status."
                }
                throw DriveFailure(status, message)
            }
            return c.inputStream.use { it.limited(MAX_BATCH) }
        } finally { c.disconnect() }
    }

    private fun json(path: String) = JSONObject(request(api + path).decodeToString())

    override fun user(): DriveUser {
        val u = json("/about?fields=user(permissionId,emailAddress)").getJSONObject("user")
        return DriveUser(u.getString("permissionId"), u.optText("emailAddress").orEmpty())
    }
    override fun startCursor() = json("/changes/startPageToken").getString("startPageToken")

    override fun files(page: String?): DrivePage {
        val query = param("trashed = false and name contains '$PREFIX'")
        val pageParam = page?.let { "&pageToken=" + param(it) }.orEmpty()
        val data = json("/files?spaces=appDataFolder&q=$query&pageSize=100&fields=nextPageToken,files(id,name)$pageParam")
        val rows = data.getJSONArray("files")
        val ids = (0 until rows.length()).mapNotNull { rows.optJSONObject(it) }
            .filter { it.optText("name")?.startsWith(PREFIX) == true }
            .mapNotNull { it.optText("id") }
        return DrivePage(ids, data.optText("nextPageToken")?.takeIf { it.isNotBlank() })
    }

    override fun changes(cursor: String): DrivePage {
        val data = json("/changes?spaces=appDataFolder&includeRemoved=false&pageSize=100&pageToken=" + param(cursor) +
            "&fields=nextPageToken,newStartPageToken,changes(removed,file(id,name,trashed))")
        val rows = data.getJSONArray("changes")
        val ids = (0 until rows.length()).mapNotNull { rows.optJSONObject(it)?.optJSONObject("file") }
            .filter { !it.optBoolean("trashed") && it.optText("name")?.startsWith(PREFIX) == true }
            .mapNotNull { it.optText("id") }
        return DrivePage(
            ids,
            data.optText("nextPageToken")?.takeIf { it.isNotBlank() },
            data.optText("newStartPageToken")?.takeIf { it.isNotBlank() },
        )
    }

    override fun read(id: String): List<StudyEdit> {
        val bytes = request(api + "/files/" + param(id) + "?alt=media")
        val data = GZIPInputStream(bytes.inputStream()).use { JSONObject(it.limited(MAX_BATCH).decodeToString()) }
        require(data.getInt("version") == 1) { "Actualiza KoreanDiary para leer este formato de estudio." }
        val rows = data.getJSONArray("edits")
        return (0 until rows.length()).map { StudyEdit.decode(rows.getJSONArray(it)) }
    }

    override fun upload(edits: List<StudyEdit>) {
        val rows = JSONArray().apply { edits.forEach { put(it.encode()) } }
        val bytes = JSONObject().put("version", 1).put("edits", rows).toString().encodeToByteArray()
        if (bytes.size > MAX_BATCH) {
            require(edits.size > 1) { "Un registro de estudio supera el tamaño de lote de Drive." }
            edits.chunked((edits.size + 1) / 2).forEach(::upload)
            return
        }
        val guid = UUID.randomUUID().toString()
        val metadata = JSONObject().put("name", "$PREFIX$guid.gz").put("parents", array("appDataFolder"))
            .put("mimeType", "application/gzip")
        val separator = "diario_$guid"
        val zipped = ByteArrayOutputStream().apply { GZIPOutputStream(this).use { it.write(bytes) } }
        val out = ByteArrayOutputStream()
        fun line(s: String) = out.write((s + "\r\n").encodeToByteArray())
        line("--$separator")
        line("Content-Type: application/json; charset=UTF-8")
        line("")
        line(metadata.toString())
        line("--$separator")
        line("Content-Type: application/gzip")
        line("")
        zipped.writeTo(out)
        line("")
        line("--$separator--")
        request("$uploadUrl?uploadType=multipart&fields=id", out.toByteArray(), "multipart/related; boundary=$separator")
    }

    private fun java.io.InputStream.limited(max: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val count = read(buffer)
            if (count < 0) return out.toByteArray()
            require(out.size() + count <= max) { "El lote de estudio es demasiado grande." }
            out.write(buffer, 0, count)
        }
    }
}
