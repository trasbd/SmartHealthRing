package com.trasbd.ringbridge.ble

/**
 * Collects the packets of one history transfer and checks that they all arrived. Works for any kind
 * of history, because it never looks at what is inside the packets.
 */
class HistoryTransfer {
    companion object {
        // A reply this long announces records. A shorter one means there is nothing to send.
        const val HEADER_SIZE = 10
    }

    private val packets = mutableListOf<ByteArray>()

    val isEmpty get() = packets.isEmpty()

    fun start() = packets.clear()

    fun add(payload: ByteArray) {
        packets.add(payload)
    }

    /** All the packets joined together. */
    fun data(): ByteArray {
        val data = ByteArray(packets.sumOf { it.size })
        var offset = 0
        for (packet in packets) {
            packet.copyInto(data, offset)
            offset += packet.size
        }
        return data
    }

    /**
     * The ring's end packet holds the packet count, byte count and checksum it sent. Returns what
     * doesn't match, or null if everything arrived.
     */
    fun findProblem(endPayload: ByteArray): String? {
        if (endPayload.size < 6) return "end packet is too short"

        // Joins two bytes into one number, low byte first
        fun u16(i: Int) =
            (endPayload[i].toInt() and 0xFF) or ((endPayload[i + 1].toInt() and 0xFF) shl 8)

        val data = data()
        // "when" without a value works like if / else if: the first line that is true wins.
        // The ring's counts are 16 bits, so they wrap on long transfers.
        return when {
            u16(0) != (packets.size and 0xFFFF) -> "got ${packets.size} of ${u16(0)} packets"
            u16(2) != (data.size and 0xFFFF) -> "got ${data.size} bytes, expected ${u16(2)}"
            u16(4) != crc16Ycbt(data) -> "checksum does not match"
            else -> null
        }
    }
}
