package com.ahmed.mersal

import com.ahmed.mersal.core.QrEncoder
import com.ahmed.mersal.core.QrPayload
import com.google.zxing.BinaryBitmap
import com.google.zxing.LuminanceSource
import com.google.zxing.common.BitMatrix
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** QR payload format + ZXing encode/decode round-trips (pure JVM). */
class QrTest {

    // ---------- payload round-trips ----------

    @Test
    fun payloadRoundTrip() {
        val text = QrPayload.encode(listOf("192.168.1.20"), 53315, "123456", "Pixel 8")
        val parsed = QrPayload.parse(text)
        assertNotNull(parsed)
        assertEquals(listOf("192.168.1.20"), parsed!!.hosts)
        assertEquals(53315, parsed.port)
        assertEquals("123456", parsed.code)
        assertEquals("Pixel 8", parsed.name)
    }

    @Test
    fun payloadRoundTripArabicName() {
        val name = "هاتف أحمد الجديد"
        val text = QrPayload.encode(listOf("10.0.0.5"), 53315, "654321", name)
        val parsed = QrPayload.parse(text)
        assertNotNull(parsed)
        assertEquals(name, parsed!!.name)
        assertEquals("654321", parsed.code)
    }

    @Test
    fun payloadParsesMultiHostList() {
        // Hand-built payload with a comma-separated host list (forward-compat:
        // future writers may advertise several interfaces; parsers must cope).
        val text = "mersal://connect?v=1&host=10.0.0.2,192.168.1.20&port=53315&code=112233&name=Peer"
        val parsed = QrPayload.parse(text)
        assertNotNull(parsed)
        assertEquals(listOf("10.0.0.2", "192.168.1.20"), parsed!!.hosts)
        assertEquals("10.0.0.2", parsed.primaryHost)
        // And the encoder writes lists the same way.
        val encoded = QrPayload.encode(listOf("10.0.0.2", "192.168.1.20"), 53315, "112233", "Peer")
        assertEquals(parsed.hosts, QrPayload.parse(encoded)!!.hosts)
    }

    // ---------- malformed payload rejection ----------

    @Test
    fun payloadRejectsWrongScheme() {
        assertNull(QrPayload.parse("https://connect?v=1&host=1.2.3.4&port=53315&code=123456"))
        assertNull(QrPayload.parse("mersal://send?v=1&host=1.2.3.4&port=53315&code=123456"))
        assertNull(QrPayload.parse("hello world"))
        assertNull(QrPayload.parse(""))
    }

    @Test
    fun payloadRejectsMissingCode() {
        assertNull(QrPayload.parse("mersal://connect?v=1&host=1.2.3.4&port=53315"))
        assertNull(QrPayload.parse("mersal://connect?v=1&host=1.2.3.4&port=53315&code="))
        assertNull(QrPayload.parse("mersal://connect?v=1&host=1.2.3.4&port=53315&code=%20"))
    }

    @Test
    fun payloadRejectsBadPort() {
        assertNull(QrPayload.parse("mersal://connect?v=1&host=1.2.3.4&port=abc&code=123456"))
        assertNull(QrPayload.parse("mersal://connect?v=1&host=1.2.3.4&port=0&code=123456"))
        assertNull(QrPayload.parse("mersal://connect?v=1&host=1.2.3.4&port=99999&code=123456"))
        assertNull(QrPayload.parse("mersal://connect?v=1&host=1.2.3.4&code=123456"))
    }

    @Test
    fun payloadRejectsMissingHost() {
        assertNull(QrPayload.parse("mersal://connect?v=1&port=53315&code=123456"))
        assertNull(QrPayload.parse("mersal://connect?v=1&host=&port=53315&code=123456"))
        assertNull(QrPayload.parse("mersal://connect"))
    }

    // ---------- ZXing matrix + decode round-trip ----------

    @Test
    fun matrixHasExpectedSizeAndBothModuleKinds() {
        val matrix = QrEncoder.encodeMatrix("mersal test", 256)
        assertEquals(256, matrix.width)
        assertEquals(256, matrix.height)
        var dark = 0
        var light = 0
        for (y in 0 until matrix.height) {
            for (x in 0 until matrix.width) {
                if (matrix[x, y]) dark++ else light++
            }
        }
        assertTrue("matrix must contain dark modules", dark > 0)
        assertTrue("matrix must contain light modules (not blank/solid)", light > 0)
    }

    @Test
    fun decodeOfGeneratedQrRoundTripsPayload() {
        val payload = QrPayload.encode(listOf("192.168.1.20"), 53315, "123456", "هاتف أحمد")
        val matrix = QrEncoder.encodeMatrix(payload, 512)
        val decoded = QRCodeReader().decode(
            BinaryBitmap(HybridBinarizer(BitMatrixLuminanceSource(matrix)))
        ).text
        assertEquals(payload, decoded)
        // And the decoded text parses back to the same connect values.
        val parsed = QrPayload.parse(decoded)
        assertNotNull(parsed)
        assertEquals("123456", parsed!!.code)
        assertEquals("هاتف أحمد", parsed.name)
        assertFalse(QrPayload.isMersal("https://example.com"))
        assertTrue(QrPayload.isMersal(payload))
    }

    /** Feeds a ZXing BitMatrix to the decoder as a luminance source (JVM tests). */
    private class BitMatrixLuminanceSource(private val matrix: BitMatrix) :
        LuminanceSource(matrix.width, matrix.height) {

        override fun getRow(y: Int, row: ByteArray?): ByteArray {
            val r = if (row != null && row.size >= width) row else ByteArray(width)
            for (x in 0 until width) {
                r[x] = if (matrix[x, y]) 0 else 255.toByte()
            }
            return r
        }

        override fun getMatrix(): ByteArray {
            val out = ByteArray(width * height)
            var i = 0
            for (y in 0 until height) {
                for (x in 0 until width) {
                    out[i++] = if (matrix[x, y]) 0 else 255.toByte()
                }
            }
            return out
        }
    }
}
