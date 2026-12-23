package app.opentv.cast

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class CastWireTest {

    @Test
    fun `a message survives the wire`() {
        val message = CastMessage("sender-0", "receiver-0", CastMessage.NS_RECEIVER, """{"type":"LAUNCH","appId":"CC1AD845","requestId":1}""")
        val out = ByteArrayOutputStream()
        message.writeTo(out)
        val bytes = out.toByteArray()
        // Four-byte big-endian length, then the body.
        assertThat(((bytes[2].toInt() and 0xFF) shl 8) or (bytes[3].toInt() and 0xFF)).isEqualTo(bytes.size - 4)
        assertThat(CastMessage.readFrom(ByteArrayInputStream(bytes))).isEqualTo(message)
    }

    @Test
    fun `encoding matches the protobuf a Chromecast expects`() {
        // protocol_version=0, source "a", destination "b", namespace "n", payload_type=0, payload "{}"
        val expected = byteArrayOf(
            0x08, 0x00, 0x12, 0x01, 'a'.code.toByte(), 0x1A, 0x01, 'b'.code.toByte(),
            0x22, 0x01, 'n'.code.toByte(), 0x28, 0x00, 0x32, 0x02, '{'.code.toByte(), '}'.code.toByte(),
        )
        assertThat(CastMessage("a", "b", "n", "{}").encode()).isEqualTo(expected)
    }

    @Test
    fun `long payloads and non-ASCII titles round trip`() {
        val payload = """{"title":"Čeština 日本語 ${"x".repeat(5000)}"}"""
        val message = CastMessage("sender-0", "web-12", CastMessage.NS_MEDIA, payload)
        assertThat(CastMessage.decode(message.encode())).isEqualTo(message)
    }

    @Test
    fun `fields a newer receiver adds are skipped`() {
        val body = ByteArrayOutputStream()
        body.write(CastMessage("s", "d", "n", "p").encode())
        body.write(byteArrayOf(0x38, 0x05)) // field 7 varint
        body.write(byteArrayOf(0x42, 0x02, 0x01, 0x02)) // field 8 bytes
        assertThat(CastMessage.decode(body.toByteArray())).isEqualTo(CastMessage("s", "d", "n", "p"))
    }

    @Test(expected = java.io.IOException::class)
    fun `a length that runs off the end is refused`() {
        CastMessage.decode(byteArrayOf(0x12, 0x7F, 'a'.code.toByte()))
    }

    @Test(expected = java.io.IOException::class)
    fun `an absurd frame length is refused before allocating`() {
        CastMessage.readFrom(ByteArrayInputStream(byteArrayOf(0x7F, 0x00, 0x00, 0x00, 0x01)))
    }
}
