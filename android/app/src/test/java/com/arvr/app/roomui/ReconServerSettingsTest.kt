package com.arvr.app.roomui

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class ReconServerSettingsTest {
    @Test
    fun `fills in scheme and port for a typed Wi-Fi address`() {
        assertEquals("http://192.168.1.20:8000", ReconServerAddress.normalize(" 192.168.1.20 "))
        assertEquals("http://10.0.0.5:9001", ReconServerAddress.normalize("10.0.0.5:9001/"))
        assertEquals("http://my-pc.local:8000", ReconServerAddress.normalize("HTTP://My-PC.local"))
        assertEquals("https://scan.example.com", ReconServerAddress.normalize("https://scan.example.com/"))
    }

    @Test
    fun `refuses unencrypted http outside a private network`() {
        for (address in listOf("http://scan.example.com", "8.8.8.8", "172.32.0.1", "100.128.0.1", "192.168.1.20.evil.com")) {
            assertThrows(IllegalArgumentException::class.java, { ReconServerAddress.normalize(address) }, address)
        }
    }

    @Test
    fun `refuses text that is not a plain server address`() {
        for (address in listOf("", "   ", "ftp://10.0.0.5", "http://", "10.0.0.5:99999", "10.0.0.5/path", "user@10.0.0.5", "not an address")) {
            assertThrows(IllegalArgumentException::class.java, { ReconServerAddress.normalize(address) }, address)
        }
    }

    @Test
    fun `settings survive a restart and a damaged file is treated as unset`(@TempDir folder: File) {
        val file = File(folder, "nested/recon_server.json")
        assertNull(ReconServerStore(file).load())

        val config = ReconServerConfig("http://192.168.1.20:8000", "secret")
        ReconServerStore(file).save(config)
        assertEquals(config, ReconServerStore(file).load())
        ReconServerStore(file).save(config.copy(token = null))
        assertNull(ReconServerStore(file).load()?.token)

        file.writeText("{broken")
        assertNull(ReconServerStore(file).load())
    }

    @Test
    fun `token is not printed`() {
        assertFalse(ReconServerConfig("http://10.0.0.5:8000", "secret").toString().contains("secret"))
    }
}
