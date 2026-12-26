package com.trasbd.ringbridge.ble

/**
 * The ring's checksum formula. The ring uses it for two unrelated things: the end of every frame
 * ([FrameCodec]), and the totals for a whole history transfer ([HistoryTransfer]).
 */
// CHANGED: moved out of FrameCodec, code unchanged. It is only math on some bytes, so neither of
// the two should own it.
fun crc16Ycbt(data: ByteArray, seed: Int = 0xFFFF): Int {
    var s = seed and 0xFFFF

    for (b in data) {
        val byte = b.toInt() and 0xFF

        val swapped = ((s shl 8) and 0xFF00) or ((s ushr 8) and 0x00FF)
        var s2 = swapped xor byte

        s2 = s2 xor ((s2 and 0xFF) ushr 4)
        val s3 = s2 xor ((s2 shl 12) and 0xFFFF)

        s = s3 xor (((s3 and 0xFF) shl 5) and 0xFFFF)
        s = s and 0xFFFF
    }

    return s
}
