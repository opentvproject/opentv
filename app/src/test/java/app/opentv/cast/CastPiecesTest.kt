package app.opentv.cast

import app.opentv.ui.cast.parseLanAddress
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class CastPiecesTest {
    private fun txt(vararg pairs: Pair<String, String>) = pairs.associate { it.first to it.second.toByteArray() }

    @Test
    fun `a device is named as its owner named it`() {
        val device = CastDiscovery.describe(
            "Chromecast-b7c1f0aa11223344556677889900aabb", "192.168.1.40", 8009,
            txt("fn" to "Family Room TV", "md" to "Chromecast"),
        )!!
        assertThat(device.name).isEqualTo("Family Room TV")
        assertThat(device.model).isEqualTo("Chromecast")
        assertThat(device.host).isEqualTo("192.168.1.40")
        assertThat(device.port).isEqualTo(8009)
    }

    @Test
    fun `without a friendly name the service name has to do`() {
        val device = CastDiscovery.describe("Google-Nest-Hub-0123456789abcdef", "192.168.1.41", 0, emptyMap())!!
        assertThat(device.name).isEqualTo("Google Nest Hub")
        assertThat(device.port).isEqualTo(CastDevice.DEFAULT_PORT)
        assertThat(device.model).isNull()
    }

    @Test
    fun `speaker groups are left out`() {
        assertThat(CastDiscovery.describe("Google-Cast-Group-abc", "192.168.1.42", 32187, txt("fn" to "Downstairs", "md" to "Google Cast Group"))).isNull()
    }

    @Test
    fun `a blank or missing text record does not break the name`() {
        val device = CastDiscovery.describe("Chromecast-abc", "192.168.1.43", 8009, mapOf("fn" to null, "md" to "  ".toByteArray()))!!
        assertThat(device.name).isEqualTo("Chromecast")
        assertThat(device.model).isNull()
    }

    @Test
    fun `only home network addresses can be typed in`() {
        assertThat(parseLanAddress(" 192.168.1.20 ")).isEqualTo("192.168.1.20")
        assertThat(parseLanAddress("10.0.0.7")).isEqualTo("10.0.0.7")
        assertThat(parseLanAddress("172.16.4.4")).isEqualTo("172.16.4.4")
        // Out on the internet, or not an address at all.
        assertThat(parseLanAddress("8.8.8.8")).isNull()
        assertThat(parseLanAddress("172.32.0.1")).isNull()
        assertThat(parseLanAddress("example.com")).isNull()
        assertThat(parseLanAddress("192.168.1")).isNull()
        assertThat(parseLanAddress("192.168.1.256")).isNull()
        assertThat(parseLanAddress("192.168.1.20:8009")).isNull()
        assertThat(parseLanAddress("192.168.1.-2")).isNull()
        assertThat(parseLanAddress("")).isNull()
    }
}
