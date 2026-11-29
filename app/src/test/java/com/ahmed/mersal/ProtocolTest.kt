package com.ahmed.mersal

import com.ahmed.mersal.core.Protocol
import com.ahmed.mersal.core.str
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class ProtocolTest {

    @Test fun frameEncodeDecode() {
        val msg = Protocol.msg("hello", "name" to "Pixel", "code" to "123456")
        val bytes = Protocol.encode(msg)
        assertEquals('\n'.code.toByte(), bytes.last())
        val channel = Protocol.Channel(ByteArrayInputStream(bytes), ByteArrayOutputStream())
        val decoded = channel.receive()
        assertEquals("hello", decoded?.str("type"))
        assertEquals("Pixel", decoded?.str("name"))
        assertEquals("123456", decoded?.str("code"))
    }

    @Test fun fileHeaderRoundTrip() {
        val header = Protocol.FileHeader("f0", "docs/report.pdf", 98765, "deadbeef")
        val back = Protocol.FileHeader.fromJson(header.toJson())
        assertEquals(header, back)
    }

    @Test fun fileHeaderRejectsTraversal() {
        val evil = linkedMapOf<String, Any?>(
            "id" to "f0", "path" to "../../etc/passwd", "size" to 10L, "sha256" to ""
        )
        assertNull(Protocol.FileHeader.fromJson(evil))
        val negative = linkedMapOf<String, Any?>(
            "id" to "f0", "path" to "ok.txt", "size" to -1L, "sha256" to ""
        )
        assertNull(Protocol.FileHeader.fromJson(negative))
    }

    @Test fun rawDataFramingWithResumeSkip() {
        // Sender writes a control line, then file bytes starting from offset 4000.
        val payload = ByteArray(10_000) { (it % 253).toByte() }
        val wire = ByteArrayOutputStream()
        val sender = Protocol.Channel(ByteArrayInputStream(ByteArray(0)), wire)
        sender.send(Protocol.msg("file_start", "id" to "f0", "offset" to 4000L, "length" to 6000L))
        sender.writeFrom(ByteArrayInputStream(payload), skip = 4000, length = 6000)

        val receiver = Protocol.Channel(ByteArrayInputStream(wire.toByteArray()), ByteArrayOutputStream())
        val header = receiver.receive()
        assertEquals("file_start", header?.str("type"))
        assertEquals(4000L, header?.get("offset") as Long)
        val sink = ByteArrayOutputStream()
        receiver.readExactly(6000, sink)
        assertArrayEquals(payload.copyOfRange(4000, 10_000), sink.toByteArray())
    }

    @Test fun readExactlyIntoSink() {
        val payload = ByteArray(5000) { (255 - it % 256).toByte() }
        val wire = ByteArrayOutputStream()
        val sender = Protocol.Channel(ByteArrayInputStream(ByteArray(0)), wire)
        sender.writeFrom(ByteArrayInputStream(payload), skip = 1000, length = 4000)
        val receiver = Protocol.Channel(ByteArrayInputStream(wire.toByteArray()), ByteArrayOutputStream())
        val sink = ByteArrayOutputStream()
        var progressed = 0L
        receiver.readExactly(4000, sink) { n -> progressed += n }
        assertEquals(4000L, progressed)
        assertArrayEquals(payload.copyOfRange(1000, 5000), sink.toByteArray())
    }
}
