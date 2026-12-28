// 纯 Kotlin 传输层抽象接口，解耦协议会话与底层通道（当前实现 RFCOMM，预留 BLE GATT 扩展）。
package com.nanamitech.melodycheat.protocol

import kotlinx.coroutines.flow.Flow

/** 底层传输通道类型。 */
enum class TransportType {
    RFCOMM_SPP,
    BLE_GATT,
}

/** 已建立连接的传输通道元信息。 */
data class TransportConnectionInfo(
    val uuid: String,
    val isInsecure: Boolean = false,
    val transportType: TransportType = TransportType.RFCOMM_SPP,
)

/**
 * 耳机控制协议传输抽象，隔离 Android BluetoothSocket 与纯协议会话状态机。
 */
interface PodTransport {
    /** 当前通道是否处于可用连接状态。 */
    val isConnected: Boolean

    /** 当前已建立的传输通道元信息，未连接时为 null。 */
    val connectionInfo: TransportConnectionInfo?

    /** 经由分帧重组后的完整 OPOv1 下行报文流。 */
    val incomingPackets: Flow<ByteArray>

    /** 建立底层连接并启动收包循环，返回命中的通道信息。 */
    suspend fun connect(): TransportConnectionInfo

    /** 向底层通道同步写入完整 OPOv1 报文。 */
    suspend fun write(packet: ByteArray)

    /** 关闭通道并释放底层资源。 */
    suspend fun close()
}
