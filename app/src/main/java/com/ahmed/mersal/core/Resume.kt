package com.ahmed.mersal.core

/** Resume-offset rules for the Mersal protocol (.part files on the receiver). */
object Resume {

    /**
     * How many bytes of [fileSize] the sender still has to send, given the receiver
     * already holds [partialSize] bytes in its .part file.
     * - partial <= 0            -> send everything
     * - 0 < partial < fileSize  -> resume from partial
     * - partial == fileSize     -> nothing to send (verify-only)
     * - partial > fileSize      -> corrupt .part; restart from 0
     */
    fun resumeOffset(fileSize: Long, partialSize: Long): Long {
        if (fileSize <= 0) return 0
        if (partialSize <= 0) return 0
        if (partialSize > fileSize) return 0
        return partialSize
    }

    fun bytesRemaining(fileSize: Long, partialSize: Long): Long {
        val off = resumeOffset(fileSize, partialSize)
        return (fileSize - off).coerceAtLeast(0)
    }

    fun isComplete(fileSize: Long, partialSize: Long): Boolean =
        fileSize > 0 && partialSize == fileSize
}
