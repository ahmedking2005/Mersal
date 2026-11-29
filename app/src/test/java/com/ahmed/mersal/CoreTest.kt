package com.ahmed.mersal

import com.ahmed.mersal.core.HashUtil
import com.ahmed.mersal.core.MiniJson
import com.ahmed.mersal.core.Resume
import com.ahmed.mersal.core.Sanitize
import com.ahmed.mersal.core.TransferState
import com.ahmed.mersal.core.long
import com.ahmed.mersal.core.obj
import com.ahmed.mersal.core.str
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class MiniJsonTest {
    @Test fun roundTripNested() {
        val src = linkedMapOf<String, Any?>(
            "name" to "مِرسال", "size" to 1234567890123L, "ok" to true, "nothing" to null,
            "files" to listOf(linkedMapOf<String, Any?>("id" to "f1", "size" to 42L))
        )
        val parsed = MiniJson.parseObject(MiniJson.stringify(src))
        assertEquals("مِرسال", parsed.str("name"))
        assertEquals(1234567890123L, parsed.long("size"))
        assertEquals(true, parsed["ok"])
        assertTrue(parsed.containsKey("nothing"))
        val files = parsed["files"] as List<*>
        @Suppress("UNCHECKED_CAST")
        assertEquals(42L, (files[0] as Map<String, Any?>).long("size"))
    }

    @Test fun escapes() {
        val tricky = "a\"b\\c\nd\te"
        val parsed = MiniJson.parseObject(MiniJson.stringify(linkedMapOf<String, Any?>("s" to tricky)))
        assertEquals(tricky, parsed.str("s"))
    }

    @Test fun parsesRealWorldShape() {
        val m = MiniJson.parseObject("""{"type":"offer","files":[{"id":"f0","path":"a/b.txt","size":7,"sha256":"x"}]}""")
        assertEquals("offer", m.str("type"))
        val f = (m["files"] as List<*>)[0] as Map<*, *>
        assertEquals("a/b.txt", f["path"])
    }

    @Test fun rejectsGarbage() {
        var threw = false
        try { MiniJson.parse("{not json") } catch (e: Exception) { threw = true }
        assertTrue(threw)
    }
}

class HashUtilTest {
    @Test fun knownVectors() {
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            HashUtil.sha256Hex("abc".toByteArray(Charsets.UTF_8))
        )
        assertEquals(
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            HashUtil.sha256Hex(ByteArray(0))
        )
    }

    @Test fun fileAndPrefix() {
        val dir = createTempDir("mersal-hash")
        val f = File(dir, "data.bin")
        val bytes = ByteArray(10_000) { (it % 251).toByte() }
        f.writeBytes(bytes)
        assertEquals(HashUtil.sha256Hex(bytes), HashUtil.sha256Hex(f))
        val prefix = bytes.copyOfRange(0, 4000)
        assertEquals(HashUtil.sha256Hex(prefix), HashUtil.sha256HexPrefix(f, 4000))
    }
}

class SanitizeTest {
    @Test fun fileNameStripsPaths() {
        assertEquals("evil.txt", Sanitize.fileName("../../evil.txt"))
        assertEquals("evil.txt", Sanitize.fileName("..\\..\\evil.txt"))
        assertEquals("file", Sanitize.fileName(""))
        assertEquals("file", Sanitize.fileName(".."))
        assertEquals("normal name.pdf", Sanitize.fileName("normal name.pdf"))
    }

    @Test fun relativePathAcceptsNormal() {
        assertEquals("a/b/c.txt", Sanitize.relativePath("a/b/c.txt"))
        assertEquals("a/b.txt", Sanitize.relativePath("a//b.txt"))
        assertEquals("ملف.txt", Sanitize.relativePath("ملف.txt"))
    }

    @Test fun relativePathRejectsTraversal() {
        assertNull(Sanitize.relativePath("../secret"))
        assertNull(Sanitize.relativePath("a/../../secret"))
        assertNull(Sanitize.relativePath("/etc/passwd"))
        assertNull(Sanitize.relativePath("C:/Windows/evil"))
        assertNull(Sanitize.relativePath("a/./b"))
        assertNull(Sanitize.relativePath(""))
        assertNull(Sanitize.relativePath(null))
    }

    @Test fun resolveUnderStaysInside() {
        val root = createTempDir("mersal-sanitize")
        assertTrue(Sanitize.resolveUnder(root, "sub/ok.txt") != null)
        assertNull(Sanitize.resolveUnder(root, "../escape.txt"))
        assertNull(Sanitize.resolveUnder(root, "sub/../../escape.txt"))
    }

    @Test fun formatSizeWorks() {
        assertEquals("0 B", Sanitize.formatSize(0))
        assertEquals("1.5 KB", Sanitize.formatSize(1536))
    }
}

class ResumeTest {
    @Test fun offsets() {
        assertEquals(0L, Resume.resumeOffset(1000, 0))
        assertEquals(0L, Resume.resumeOffset(1000, -5))
        assertEquals(400L, Resume.resumeOffset(1000, 400))
        assertEquals(1000L, Resume.resumeOffset(1000, 1000))
        assertEquals(0L, Resume.resumeOffset(1000, 1500)) // corrupt .part restarts
        assertEquals(600L, Resume.bytesRemaining(1000, 400))
        assertTrue(Resume.isComplete(1000, 1000))
        assertFalse(Resume.isComplete(1000, 999))
    }
}

class TransferStateTest {
    @Test fun legalPath() {
        var s = TransferState.QUEUED
        assertTrue(s.canMoveTo(TransferState.CONNECTING))
        s = TransferState.CONNECTING
        assertTrue(s.canMoveTo(TransferState.WAITING_ACCEPT))
        s = TransferState.WAITING_ACCEPT
        assertTrue(s.canMoveTo(TransferState.TRANSFERRING))
        s = TransferState.TRANSFERRING
        assertTrue(s.canMoveTo(TransferState.VERIFYING))
        s = TransferState.VERIFYING
        assertTrue(s.canMoveTo(TransferState.COMPLETED))
    }

    @Test fun illegalAndTerminal() {
        assertFalse(TransferState.QUEUED.canMoveTo(TransferState.COMPLETED))
        assertFalse(TransferState.COMPLETED.canMoveTo(TransferState.TRANSFERRING))
        assertFalse(TransferState.FAILED.canMoveTo(TransferState.QUEUED))
        assertTrue(TransferState.WAITING_ACCEPT.canMoveTo(TransferState.REJECTED))
        assertTrue(TransferState.TRANSFERRING.canMoveTo(TransferState.CANCELLED))
    }
}
