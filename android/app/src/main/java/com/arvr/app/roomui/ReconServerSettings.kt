package com.arvr.app.roomui

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Address and access token of the computer that runs services/room-recon. */
@Serializable
data class ReconServerConfig(
    val baseUrl: String,
    val token: String? = null,
) {
    // Keeps the token out of logs and crash reports.
    override fun toString(): String = "ReconServerConfig(baseUrl=$baseUrl, token=${if (token == null) "none" else "set"})"
}

/** Turns what a person types ("192.168.1.20") into a full server address. */
object ReconServerAddress {
    const val DEFAULT_PORT = 8000

    /**
     * Returns a normalized base URL, or throws [IllegalArgumentException] with a message for the user.
     * Unencrypted `http` is accepted only for addresses on a private network, because room photos
     * and the token would otherwise cross the internet in the clear.
     */
    fun normalize(input: String): String {
        val text = input.trim().trimEnd('/')
        require(text.isNotEmpty()) { "Enter the server address." }
        val uri = try {
            URI(if ("://" in text) text else "http://$text")
        } catch (e: Exception) {
            throw IllegalArgumentException(INVALID, e)
        }
        val scheme = uri.scheme?.lowercase()
        require(scheme == "http" || scheme == "https") { "The address must start with http:// or https://." }
        val host = uri.host
        require(
            !host.isNullOrBlank() && uri.userInfo == null && uri.query == null && uri.fragment == null &&
                uri.path.isNullOrEmpty() && (uri.port == -1 || uri.port in 1..65535),
        ) { INVALID }
        require(scheme == "https" || isPrivateHost(host)) {
            "Use an https:// address for servers outside your own network."
        }
        val port = if (uri.port == -1 && scheme == "http") DEFAULT_PORT else uri.port
        return "$scheme://${host.lowercase()}${if (port == -1) "" else ":$port"}"
    }

    internal fun isPrivateHost(host: String): Boolean {
        val name = host.lowercase()
        if (name == "localhost" || name.endsWith(".local")) return true
        val octets = name.split('.').map { it.toIntOrNull() ?: return false }
        if (octets.size != 4 || octets.any { it !in 0..255 }) return false
        val (a, b) = octets
        return a == 10 || a == 127 ||
            (a == 172 && b in 16..31) ||
            (a == 192 && b == 168) ||
            (a == 169 && b == 254) ||
            (a == 100 && b in 64..127) // carrier-grade NAT range, used by Tailscale
    }

    private const val INVALID = "That does not look like a server address. Example: 192.168.1.20:8000"
}

/** Saves the server settings on this phone. The file is excluded from cloud backup. */
class ReconServerStore(private val file: File) {
    fun load(): ReconServerConfig? = try {
        if (file.exists()) json.decodeFromString(ReconServerConfig.serializer(), file.readText()) else null
    } catch (_: IOException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }

    @Throws(IOException::class)
    fun save(config: ReconServerConfig) {
        file.parentFile?.mkdirs()
        val temporary = File(file.path + ".tmp")
        temporary.writeText(json.encodeToString(ReconServerConfig.serializer(), config))
        Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
    }

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        fun from(context: Context) = ReconServerStore(File(context.noBackupFilesDir, "recon_server.json"))
    }
}
