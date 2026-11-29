package com.ahmed.mersal

import com.ahmed.mersal.core.MiniJson
import com.ahmed.mersal.data.HistoryEntry
import com.ahmed.mersal.data.HistoryStore
import com.ahmed.mersal.localsend.LocalSendSessions
import com.ahmed.mersal.localsend.LsDeviceInfo
import com.ahmed.mersal.localsend.LsFileDto
import com.ahmed.mersal.net.DiscoveryCodec
import com.ahmed.mersal.web.MultipartParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class LocalSendDtoTest {
    private val info = LsDeviceInfo(
        alias = "Ahmed Phone", deviceModel = "Infinix", fingerprint = "fp-123", port = 53317, protocol = "http"
    )

    @Test fun deviceInfoRoundTrip() {
        val back = LsDeviceInfo.fromJson(info.toJson())
        assertEquals(info, back)
    }

    @Test fun fileDtoRoundTrip() {
        val dto = LsFileDto("id1", "photo.jpg", 2048, "image/jpeg", sha256 = "abc")
        assertEquals(dto, LsFileDto.fromJson(dto.toJson()))
    }

    @Test fun prepareRequestParse() {
        val sessions = LocalSendSessions()
        val body = MiniJson.stringify(
            linkedMapOf<String, Any?>(
                "info" to info.toJson(),
                "files" to linkedMapOf<String, Any?>(
                    "id1" to LsFileDto("id1", "a.bin", 10, "application/octet-stream").toJson()
                )
            )
        )
        val parsed = sessions.parsePrepareRequest(body)
        assertNotNull(parsed)
        assertEquals("Ahmed Phone", parsed!!.first.alias)
        assertEquals(1, parsed.second.size)
        assertEquals("a.bin", parsed.second["id1"]?.fileName)
    }

    @Test fun sessionTokens() {
        val sessions = LocalSendSessions()
        val files = linkedMapOf("id1" to LsFileDto("id1", "a.bin", 10, "application/octet-stream"))
        val session = sessions.create(info, files)
        val token = session.tokens["id1"]!!
        assertTrue(sessions.tokenValid(session.id, "id1", token))
        assertFalse(sessions.tokenValid(session.id, "id1", "wrong"))
        assertFalse(sessions.tokenValid(session.id, "nope", token))
        assertFalse(sessions.tokenValid("no-session", "id1", token))
        val response = MiniJson.parseObject(sessions.prepareResponseJson(session))
        assertEquals(session.id, response["sessionId"])
        @Suppress("UNCHECKED_CAST")
        assertEquals(token, (response["files"] as Map<String, Any?>)["id1"])
        sessions.cancel(session.id)
        assertFalse(sessions.tokenValid(session.id, "id1", token))
        assertNull(sessions.get(session.id))
    }

    @Test fun prepareRequestRejectsEmpty() {
        val sessions = LocalSendSessions()
        assertNull(sessions.parsePrepareRequest("""{"info":${MiniJson.stringify(info.toJson())},"files":{}}"""))
        assertNull(sessions.parsePrepareRequest("not json"))
    }
}

class MultipartTest {
    @Test fun parsesTwoParts() {
        val boundary = "----MersalBoundary1234"
        val fileBytes = byteArrayOf(1, 2, 3, 4, 5, 0, 127)
        val body = java.io.ByteArrayOutputStream()
        fun w(s: String) = body.write(s.toByteArray(Charsets.UTF_8))
        w("--$boundary\r\n")
        w("Content-Disposition: form-data; name=\"note\"\r\n\r\n")
        w("hello")
        w("\r\n--$boundary\r\n")
        w("Content-Disposition: form-data; name=\"file\"; filename=\"a.bin\"\r\n")
        w("Content-Type: application/octet-stream\r\n\r\n")
        body.write(fileBytes)
        w("\r\n--$boundary--\r\n")
        val parts = MultipartParser.parse(body.toByteArray(), boundary)
        assertEquals(2, parts.size)
        assertEquals("note", parts[0].name)
        assertEquals("hello", String(parts[0].bytes, Charsets.UTF_8))
        assertEquals("file", parts[1].name)
        assertEquals("a.bin", parts[1].fileName)
        assertTrue(fileBytes.contentEquals(parts[1].bytes))
    }

    @Test fun boundaryExtraction() {
        assertEquals("abc", MultipartParser.boundaryFrom("multipart/form-data; boundary=abc"))
        assertEquals("xyz", MultipartParser.boundaryFrom("multipart/form-data; boundary=\"xyz\""))
        assertNull(MultipartParser.boundaryFrom("text/plain"))
        assertNull(MultipartParser.boundaryFrom(null))
    }
}

class HistoryStoreTest {
    @Test fun addListPersistClear() {
        val dir = createTempDir("mersal-history")
        val file = File(dir, "history.json")
        val store = HistoryStore(file)
        store.add(HistoryEntry("1", "send", "Peer", "a.txt", 10, 1000, "completed", "mersal"))
        store.add(HistoryEntry("2", "receive", "Peer2", "b.txt", 20, 2000, "completed", "web", "/dl/b.txt"))
        assertEquals(2, store.list().size)
        assertEquals("2", store.list()[0].id) // newest first
        val reloaded = HistoryStore(file)
        assertEquals(2, reloaded.list().size)
        assertEquals("/dl/b.txt", reloaded.list()[0].savedPath)
        reloaded.clear()
        assertEquals(0, HistoryStore(file).list().size)
    }

    @Test fun corruptFileTolerated() {
        val dir = createTempDir("mersal-history2")
        val file = File(dir, "history.json")
        file.writeText("{broken")
        val store = HistoryStore(file)
        assertEquals(0, store.list().size)
        store.add(HistoryEntry("9", "send", "P", "x", 1, 1, "completed", "mersal"))
        assertEquals(1, HistoryStore(file).list().size)
    }
}

class DiscoveryCodecTest {
    @Test fun announceRoundTrip() {
        val bytes = DiscoveryCodec.encodeAnnounce("Pixel 8", 53315)
        val decoded = DiscoveryCodec.decode(bytes, bytes.size)
        assertEquals(DiscoveryCodec.TYPE_ANNOUNCE, decoded?.first)
        assertEquals("Pixel 8", decoded?.second)
        assertEquals(53315, decoded?.third)
    }

    @Test fun discoverRoundTrip() {
        val bytes = DiscoveryCodec.encodeDiscover("Mersal")
        val decoded = DiscoveryCodec.decode(bytes, bytes.size)
        assertEquals(DiscoveryCodec.TYPE_DISCOVER, decoded?.first)
    }

    @Test fun foreignPacketsRejected() {
        val other = """{"alias":"LocalSend","announce":true}""".toByteArray(Charsets.UTF_8)
        assertNull(DiscoveryCodec.decode(other, other.size))
        assertNull(DiscoveryCodec.decode(byteArrayOf(1, 2, 3), 3))
    }
}
