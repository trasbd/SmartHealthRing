package com.trasbd.ringbridge.protocol

import com.trasbd.ringbridge.ble.RingClient

/**
 * One kind of health data the ring stores: how to ask for it, and how to clear it afterwards. What the
 * records mean is up to [HealthSession].
 *
 * @param deletes commands that clear it from the ring once saved
 * @param waitUntilOver leave recent records on the ring during a sync, as they may still be growing
 */
data class HealthType(
    val name: String,
    val subtype: Int,
    val deletes: List<Int>,
    val waitUntilOver: Boolean = false
) {
    // Worked out from subtype, so the two can't disagree.
    val request get() = RingClient.cmd(HealthSession.HEALTH_GROUP, subtype)

    companion object {
        /**
         * Every kind of health data the app can sync, in sync order. This replaces HEALTH_TYPES, which
         * was in HealthSession. To add one: add a line here, a decoder in HealthSession
         * (unpackHealthData) and a writer in HealthConnectWriter.
         */
        val ALL = listOf(
            HealthType("Health", HealthSession.ALL_HEALTH_TYPE, HealthSession.DELETE_HEALTH_CMD),
            HealthType(
                "Sleep",
                HealthSession.SLEEP_HEALTH_TYPE,
                listOf(HealthSession.DELETE_SLEEP_CMD),
                waitUntilOver = true
            )
        )
    }
}
