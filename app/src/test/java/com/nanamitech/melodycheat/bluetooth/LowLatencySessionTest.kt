// LowLatencySession 握手流程、Seq ACK 闭环校验、拒绝回滚与主动推送状态同步单元测试。
package com.nanamitech.melodycheat.bluetooth

import com.nanamitech.melodycheat.global.AppConstants
import com.nanamitech.melodycheat.global.FeatureIdStrategy
import com.nanamitech.melodycheat.protocol.DeviceModelEntry
import com.nanamitech.melodycheat.protocol.DeviceModelRegistry
import com.nanamitech.melodycheat.protocol.OppoCmd
import com.nanamitech.melodycheat.protocol.OppoFeatureId
import com.nanamitech.melodycheat.protocol.OppoPackets
import com.nanamitech.melodycheat.protocol.PodTransport
import com.nanamitech.melodycheat.protocol.TransportConnectionInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.io.IOException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class LowLatencySessionTest {

    /** 模拟耳机固件行为的虚拟传输层，用于脱离真机验证完整状态机。 */
    private class FakePodTransport(
        private val rejectSwitchWrite: Boolean = false,
        private val ignoreWriteInReadback: Boolean = false,
        private val responseDelayMs: Long = 0L,
        private val initialGameModeState: Boolean = false,
        private val connectFailure: IOException? = null,
    ) : PodTransport {
        private val _incoming = MutableSharedFlow<ByteArray>(extraBufferCapacity = 32)
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val sentCommands = mutableListOf<Int>()
        var gameModeState = initialGameModeState

        override var isConnected: Boolean = false
            private set

        override var connectionInfo: TransportConnectionInfo? = null
            private set

        override val incomingPackets: Flow<ByteArray> = _incoming.asSharedFlow()

        override suspend fun connect(): TransportConnectionInfo {
            connectFailure?.let { throw it }
            isConnected = true
            return TransportConnectionInfo(uuid = AppConstants.UUID_OPPO_MODERN).also {
                connectionInfo = it
            }
        }

        override suspend fun write(packet: ByteArray) {
            val cmd = OppoPackets.commandOf(packet)
            val seq = OppoPackets.seqOf(packet)
            val payload = OppoPackets.payloadOf(packet) ?: byteArrayOf()
            sentCommands += cmd
            scope.launch {
                if (responseDelayMs > 0L) delay(responseDelayMs)
                when (cmd) {
                    OppoCmd.HANDSHAKE -> _incoming.emit(
                        OppoPackets.buildPacket(OppoCmd.HANDSHAKE_RESPONSE, seq, byteArrayOf(0x00, 0x01)),
                    )
                    OppoCmd.QUERY_PRODUCT_ID -> _incoming.emit(
                        OppoPackets.buildPacket(OppoCmd.PRODUCT_ID_RESPONSE, seq, byteArrayOf(0x00, 0x10, 0x74, 0x06)),
                    )
                    OppoCmd.QUERY_NOTIFICATION_SUPPORT -> _incoming.emit(
                        OppoPackets.buildPacket(
                            OppoCmd.NOTIFICATION_SUPPORT_RESPONSE,
                            seq,
                            byteArrayOf(0x00, 0x02, 0x01, 0xF1.toByte()),
                        ),
                    )
                    OppoCmd.QUERY_STATUS -> _incoming.emit(
                        OppoPackets.buildPacket(
                            OppoCmd.QUERY_STATUS_RESPONSE,
                            seq,
                            byteArrayOf(0x00, 0x02, OppoFeatureId.MAIN.toByte(), if (gameModeState) 1 else 0, OppoFeatureId.HI_RES.toByte(), 0),
                        ),
                    )
                    OppoCmd.QUERY_BATTERY -> _incoming.emit(
                        OppoPackets.buildPacket(
                            OppoCmd.BATTERY_RESPONSE,
                            seq,
                            byteArrayOf(0x00, 0x02, 0x01, 95, 0x02, (80 or 0x80).toByte()),
                        ),
                    )
                    OppoCmd.SET_FEATURE_SWITCH -> {
                        if (rejectSwitchWrite) {
                            _incoming.emit(
                                OppoPackets.buildPacket(OppoCmd.SET_FEATURE_SWITCH_RESPONSE, seq, byteArrayOf(0x02)),
                            )
                        } else {
                            if (!ignoreWriteInReadback && payload.size >= 2) {
                                gameModeState = (payload[1].toInt() and 0xFF) == 1
                            }
                            _incoming.emit(
                                OppoPackets.buildPacket(OppoCmd.SET_FEATURE_SWITCH_RESPONSE, seq, byteArrayOf(0x00)),
                            )
                        }
                    }
                }
            }
        }

        override suspend fun close() {
            isConnected = false
            scope.cancel()
        }
    }

    private fun testRegistry() = DeviceModelRegistry(
        listOf(
            DeviceModelEntry(
                id = "067410",
                name = "OPPO Enco X3",
                brand = "oppo",
                uuid = AppConstants.UUID_OPPO_MODERN,
                gameModeFeatureId = OppoFeatureId.MAIN,
            ),
        ),
    )

    @Test
    fun `handshake identifies model, subscribes notifications, and verifies low latency toggle`() = runBlocking {
        val fake = FakePodTransport()
        val session = LowLatencySession(
            modelRegistry = testRegistry(),
            transportFactory = { _, _, _ -> fake },
        )

        val connected = session.connect("AA:BB:CC:DD:EE:FF", "OPPO Enco X3", AppConstants.RFCOMM_PROBE_UUIDS)
        assertTrue(connected)
        delay(120)

        val ready = session.state.value
        assertEquals(SessionPhase.READY, ready.phase)
        assertEquals("067410", ready.productId)
        assertEquals("OPPO Enco X3", ready.matchedModel?.name)
        assertEquals(95, ready.battery.left?.level)
        assertEquals(true, ready.battery.right?.isCharging)
        assertTrue(fake.sentCommands.contains(OppoCmd.REGISTER_MULTI_NOTIFICATION))

        val outcome = session.setLowLatency(true)
        assertTrue(outcome.success)
        assertEquals(true, outcome.actualEnabled)
        assertEquals(true, session.state.value.lowLatencyEnabled)

        session.disconnect()
    }

    @Test
    fun `firmware rejection rolls back low latency toggle state`() = runBlocking {
        val fake = FakePodTransport(rejectSwitchWrite = true)
        val session = LowLatencySession(
            modelRegistry = testRegistry(),
            transportFactory = { _, _, _ -> fake },
        )

        assertTrue(session.connect("AA:BB:CC:DD:EE:FF", "OPPO Enco X3", AppConstants.RFCOMM_PROBE_UUIDS, FeatureIdStrategy.FORCE_MAIN_28))
        delay(120)

        val outcome = session.setLowLatency(true)
        assertFalse(outcome.success)
        assertEquals(false, session.state.value.lowLatencyEnabled)

        session.disconnect()
    }

    @Test
    fun `connect waits for delayed 0x8103 and 0x810D responses before entering READY`() = runBlocking {
        val fake = FakePodTransport(responseDelayMs = 180L, initialGameModeState = true)
        val session = LowLatencySession(
            modelRegistry = testRegistry(),
            transportFactory = { _, _, _ -> fake },
        )

        assertTrue(session.connect("AA:BB:CC:DD:EE:FF", "Unknown Bud", AppConstants.RFCOMM_PROBE_UUIDS))
        // 无需额外 delay，进入 READY 时 Product ID、机型与初始低延迟状态应已就绪
        val ready = session.state.value
        assertEquals(SessionPhase.READY, ready.phase)
        assertEquals("067410", ready.productId)
        assertEquals("OPPO Enco X3", ready.matchedModel?.name)
        assertEquals(true, ready.lowLatencyEnabled)

        session.disconnect()
    }

    @Test
    fun `connect failure preserving underlying socket error triggers conflict detection`() = runBlocking {
        val fake = FakePodTransport(
            connectFailure = IOException("所有候选 RFCOMM UUID 均连接失败: read failed, socket might closed or timeout"),
        )
        val session = LowLatencySession(
            modelRegistry = testRegistry(),
            transportFactory = { _, _, _ -> fake },
        )

        assertFalse(session.connect("AA:BB:CC:DD:EE:FF", "OPPO Enco X3", AppConstants.RFCOMM_PROBE_UUIDS))
        assertEquals(SessionPhase.ERROR, session.state.value.phase)
        assertTrue(session.state.value.possibleConflict)
    }
}
