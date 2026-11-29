package com.ahmed.mersal.core

/** Lifecycle of one transfer task (one direction, one peer, 1..n files). */
enum class TransferState {
    QUEUED, CONNECTING, WAITING_ACCEPT, TRANSFERRING, VERIFYING,
    COMPLETED, FAILED, CANCELLED, REJECTED;

    fun isTerminal(): Boolean = this == COMPLETED || this == FAILED || this == CANCELLED || this == REJECTED

    /** Legal transitions; anything else is a programming error and returns false. */
    fun canMoveTo(next: TransferState): Boolean {
        if (this == next) return true
        if (isTerminal()) return false
        return when (this) {
            QUEUED -> next in setOf(CONNECTING, WAITING_ACCEPT, TRANSFERRING, CANCELLED, FAILED)
            CONNECTING -> next in setOf(WAITING_ACCEPT, TRANSFERRING, FAILED, CANCELLED)
            WAITING_ACCEPT -> next in setOf(TRANSFERRING, REJECTED, FAILED, CANCELLED)
            TRANSFERRING -> next in setOf(VERIFYING, FAILED, CANCELLED, COMPLETED)
            VERIFYING -> next in setOf(COMPLETED, FAILED, CANCELLED)
            else -> false
        }
    }
}

/** Mutable runtime record the UI polls; all fields volatile/atomic-friendly. */
class TransferTask(
    val id: String,
    val direction: Direction,
    val peerName: String,
    val peerAddress: String,
    val fileNames: List<String>,
    val totalBytes: Long,
    val protocol: String = "mersal"
) {
    enum class Direction { SEND, RECEIVE }

    @Volatile var state: TransferState = TransferState.QUEUED
    @Volatile var doneBytes: Long = 0
    @Volatile var currentFile: String = ""
    @Volatile var error: String? = null
    @Volatile var cancelRequested: Boolean = false
    val startedAt: Long = System.currentTimeMillis()
    @Volatile var finishedAt: Long = 0

    fun moveTo(next: TransferState): Boolean {
        if (!state.canMoveTo(next)) return false
        state = next
        if (next.isTerminal()) finishedAt = System.currentTimeMillis()
        return true
    }

    fun percent(): Int {
        if (totalBytes <= 0) return if (state == TransferState.COMPLETED) 100 else 0
        return ((doneBytes * 100) / totalBytes).toInt().coerceIn(0, 100)
    }
}
