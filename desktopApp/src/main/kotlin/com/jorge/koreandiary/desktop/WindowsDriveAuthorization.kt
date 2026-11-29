package com.jorge.koreandiary.desktop

import com.jorge.koreandiary.settings.SecretStore
import com.jorge.koreandiary.sync.DriveAuthorization
import com.jorge.koreandiary.sync.GoogleStudyDrive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.awt.Desktop
import java.io.File
import java.net.*
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID

/** Cliente OAuth instalado. El navegador recibe PKCE y estado y devuelve el código solo al loopback. */
class WindowsDriveAuthorization(private val secrets: SecretStore) : DriveAuthorization {
    private var cached: String? = null
    private var expires = 0L
    private var grant: Pair<String, String>? = null
    val configured get() = secrets.has("drive-client")

    fun configure(file: File) {
        require(file.length() in 1..65536) { "Selecciona el JSON del cliente de escritorio de Google." }
        val c = JSONObject(file.readText()).optJSONObject("installed")
            ?: error("Ese JSON debe ser de tipo «Aplicación de escritorio».")
        val id = c.getString("client_id")
        require(id.endsWith(".apps.googleusercontent.com")) { "El identificador del cliente de Google es inválido." }
        val config = JSONObject().put("client_id", id).put("client_secret", c.optString("client_secret"))
        secrets.put("drive-client", config.toString())
    }

    suspend fun authorize(): String = withContext(Dispatchers.IO) {
        val client = config()
        val verifier = base64(ByteArray(48).also(SecureRandom()::nextBytes))
        val challenge = base64(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))
        val state = UUID.randomUUID().toString()
        ServerSocket(0, 8, InetAddress.getByName("127.0.0.1")).use { server ->
            val redirect = "http://127.0.0.1:" + server.localPort
            val params = mapOf("client_id" to client.getString("client_id"), "redirect_uri" to redirect,
                "response_type" to "code", "scope" to GoogleStudyDrive.SCOPE, "access_type" to "offline",
                "prompt" to "select_account consent", "state" to state, "code_challenge" to challenge, "code_challenge_method" to "S256")
            Desktop.getDesktop().browse(URI("https://accounts.google.com/o/oauth2/v2/auth?" + form(params)))
            val code = receive(server, state)
            exchange(client, mapOf("code" to code, "grant_type" to "authorization_code",
                "redirect_uri" to redirect, "code_verifier" to verifier), interactive = true)
        }
    }

    private fun receive(server: ServerSocket, state: String): String {
        val end = System.currentTimeMillis() + 180_000
        while (System.currentTimeMillis() < end) {
            server.soTimeout = (end - System.currentTimeMillis()).coerceIn(1, 180_000).toInt()
            server.accept().use { socket ->
                socket.soTimeout = 4000
                val reader = socket.getInputStream().bufferedReader(Charsets.US_ASCII)
                val line = reader.readLine().orEmpty()
                if (!line.startsWith("GET /?") || line.length > 8192) return@use
                val uri = URI(line.substringAfter("GET ").substringBefore(' '))
                val params = uri.rawQuery.split('&').associate {
                    URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('=', ""), "UTF-8")
                }
                if (uri.path != "/" || params["state"] != state) return@use
                val code = params["code"]
                val message = if (code != null) "Puedes volver a KoreanDiary." else "Se canceló la conexión con Google."
                val bytes = message.encodeToByteArray()
                socket.getOutputStream().apply {
                    write(("HTTP/1.1 200 OK\r\nContent-Type: text/plain; charset=utf-8\r\n" +
                        "Cache-Control: no-store\r\nConnection: close\r\nContent-Length: " + bytes.size + "\r\n\r\n").encodeToByteArray())
                    write(bytes)
                    flush()
                }
                return code ?: error(message)
            }
        }
        error("Venció el tiempo para conectar con Google.")
    }

    private fun config() = JSONObject(secrets.get("drive-client") ?: error("Selecciona el JSON de tu cliente de escritorio."))

    @Synchronized private fun exchange(client: JSONObject, params: Map<String, String>, interactive: Boolean): String {
        val fields = params.toMutableMap()
        fields["client_id"] = client.getString("client_id")
        client.optString("client_secret").takeIf(String::isNotEmpty)?.let { fields["client_secret"] = it }
        val c = URI("https://oauth2.googleapis.com/token").toURL().openConnection() as HttpURLConnection
        try {
            c.requestMethod = "POST"
            c.instanceFollowRedirects = false
            c.connectTimeout = 15_000
            c.readTimeout = 25_000
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            c.outputStream.use { it.write(form(fields).encodeToByteArray()) }
            check(c.responseCode in 200..299) { "Google rechazó el permiso (HTTP " + c.responseCode + "). Vuelve a conectar tu cuenta." }
            val answer = c.inputStream.bufferedReader().use { JSONObject(it.readText()) }
            val token = answer.getString("access_token")
            if (interactive) {
                grant = token to answer.getString("refresh_token")
                return token
            }
            if (answer.has("refresh_token")) secrets.put("drive-refresh", answer.getString("refresh_token"))
            cached = token
            expires = System.currentTimeMillis() + (answer.getLong("expires_in") - 60) * 1000
            return token
        } finally { c.disconnect() }
    }

    override suspend fun token(): String = withContext(Dispatchers.IO) {
        synchronized(this@WindowsDriveAuthorization) {
            cached?.takeIf { System.currentTimeMillis() < expires } ?: exchange(config(),
                mapOf("refresh_token" to (secrets.get("drive-refresh") ?: error("Vuelve a conectar con Google.")), "grant_type" to "refresh_token"), false)
        }
    }
    override suspend fun invalidate(token: String) { synchronized(this) { cached = null } }
    @Synchronized override fun accept(token: String) {
        val approved = requireNotNull(grant?.takeIf { it.first == token })
        secrets.put("drive-refresh", approved.second)
        cached = token
        expires = System.currentTimeMillis() + 60000
        grant = null
    }
    @Synchronized override fun forget() { cached = null; grant = null; secrets.put("drive-refresh", null) }

    private fun base64(bytes: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    private fun form(params: Map<String, String>) = params.entries.joinToString("&") {
        URLEncoder.encode(it.key, "UTF-8") + "=" + URLEncoder.encode(it.value, "UTF-8")
    }
}
