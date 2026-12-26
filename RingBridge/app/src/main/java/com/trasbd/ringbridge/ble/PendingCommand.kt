package com.trasbd.ringbridge.ble

import kotlinx.coroutines.CompletableDeferred

@Suppress("ArrayInDataClass")
data class PendingCommand(
    val cmd: Int,
    val group: Int,
    val subtype: Int,
    val payload: ByteArray = byteArrayOf(),
    // NEW: lets the sender wait for the ring's answer.
    /** Completes with true once the ring answers, or false if it never will. */
    // A CompletableDeferred is a result that arrives later: complete(true) sets it, await() waits
    // for it. The default value means existing code that builds a PendingCommand still works.
    val answered: CompletableDeferred<Boolean> = CompletableDeferred()
)