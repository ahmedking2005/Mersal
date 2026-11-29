package com.ahmed.mersal

import com.ahmed.mersal.core.Protocol
import com.ahmed.mersal.core.TransferState
import com.ahmed.mersal.core.TransferTask
import com.ahmed.mersal.data.HistoryEntry
import com.ahmed.mersal.net.FileSource
import com.ahmed.mersal.net.ReceiveSink
import com.ahmed.mersal.net.TransferClient
import com.ahmed.mersal.net.TransferServer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Full loopback: a real TransferServer + TransferClient talking the Mersal
 * protocol over localhost TCP, including a resumed transfer (.part pre-seeded).
 */
class EngineLoopbackTest {

    private class DirSink(private val root: File) : ReceiveSink {
        override fun partFile(relPath: String): File {
            val f = File(root, relPath + ".part")
            f.parentFile?.mkdirs()
            return f
        }

        override fun publish(relPath: String, completed: File): String {
            val dest = File(root, relPath)
            dest.parentFile?.mkdirs()
            completed.inputStream().use { input -> dest.outputStream().use { input.copyTo(it) } }
            completed.delete()
            return dest.absolutePath
        }
    }

    private fun runTransfer(
        code: String = "424242",
        providedCode: String = "424242",
        seedPartBytes: Int = 0,
        payloadSize: Int = 150_000
    ): Triple<TransferTask, File, List<HistoryEntry>> {
        val sendDir = createTempDir("mersal-send")
        val recvDir = createTempDir("mersal-recv")
        val payload = ByteArray(payloadSize) { (it * 31 % 256).toByte() }
        val srcFile = File(sendDir, "movie.bin")
        srcFile.writeBytes(payload)

        if (seedPartBytes > 0) {
            val part = File(recvDir, "movie.bin.part")
            part.writeBytes(payload.copyOfRange(0, seedPartBytes))
        }

        val history = CopyOnWriteArrayList<HistoryEntry>()
        val server = TransferServer(
            deviceName = { "Receiver" },
            expectedCode = { code },
            approve = { _, _ -> true },
            sink = DirSink(recvDir),
            onTask = {},
            onHistory = { history.add(it) }
        )
        server.start()
        Thread.sleep(300)
        try {
            val task = TransferTask(
                id = "test-session", direction = TransferTask.Direction.SEND,
                peerName = "Receiver", peerAddress = "127.0.0.1",
                fileNames = listOf("movie.bin"), totalBytes = payload.size.toLong()
            )
            TransferClient.send(
                "127.0.0.1", Protocol.PORT, providedCode, "Sender",
                listOf(FileSource(srcFile, "movie.bin")), task
            ) { history.add(it) }
            return Triple(task, File(recvDir, "movie.bin"), history)
        } finally {
            server.stop()
        }
    }

    @Test fun fullTransferVerifies() {
        val (task, received, history) = runTransfer()
        assertEquals(TransferState.COMPLETED, task.state)
        assertTrue(received.exists())
        val src = received.readBytes()
        assertEquals(150_000, src.size)
        assertTrue(history.any { it.status == "completed" && it.direction == "send" })
        assertTrue(history.any { it.status == "completed" && it.direction == "receive" })
    }

    @Test fun resumedTransferVerifies() {
        val (task, received, _) = runTransfer(seedPartBytes = 60_000)
        assertEquals(TransferState.COMPLETED, task.state)
        val expected = ByteArray(150_000) { (it * 31 % 256).toByte() }
        assertArrayEquals(expected, received.readBytes())
    }

    @Test fun wrongCodeRejected() {
        val (task, received, _) = runTransfer(providedCode = "000000")
        assertEquals(TransferState.FAILED, task.state)
        assertTrue(!received.exists())
    }
}
