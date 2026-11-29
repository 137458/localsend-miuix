package org.localsend.miuix.discovery

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.localsend.miuix.core.AppJson
import org.localsend.miuix.core.JsonFileStore
import org.localsend.miuix.core.NetworkConstants
import org.localsend.miuix.model.Device
import org.localsend.miuix.model.DeviceType
import org.localsend.miuix.model.isSameDevice
import java.io.File

@Serializable
data class FavoriteDevice(
    val alias: String,
    val fingerprint: String,
    val ip: String,
    val port: Int = NetworkConstants.DEFAULT_PORT,
    val protocol: String = "http",
    val deviceModel: String? = null,
    val deviceType: DeviceType = DeviceType.mobile,
    val download: Boolean = false,
    val customAlias: String? = null,
) {
    fun matches(device: Device): Boolean =
        isSameDevice(
            leftFingerprint = fingerprint,
            leftIp = ip,
            leftPort = port,
            rightFingerprint = device.fingerprint,
            rightIp = device.ip,
            rightPort = device.port,
        )

    fun toDevice(): Device =
        Device(
            alias = customAlias?.takeIf { it.isNotBlank() } ?: alias,
            fingerprint = fingerprint,
            port = port,
            protocol = protocol,
            ip = ip,
            deviceModel = deviceModel,
            deviceType = deviceType,
            download = download,
        )

    /**
     * 合并在线发现到的最新可达性与元数据：已记录的 `https` 不被更弱的 `http` 降级，
     * 同时保留用户自定义的 [customAlias]。
     */
    fun mergedWith(device: Device): FavoriteDevice {
        val keepHttps =
            protocol.equals("https", ignoreCase = true) &&
                !device.protocol.equals("https", ignoreCase = true)
        return copy(
            alias = device.alias.ifBlank { alias },
            fingerprint = device.fingerprint.ifBlank { fingerprint },
            ip = device.ip,
            port = if (keepHttps) port else device.port,
            protocol = if (keepHttps) protocol else device.protocol,
            deviceModel = device.deviceModel ?: deviceModel,
            deviceType = device.deviceType,
            download = device.download,
        )
    }

    companion object {
        fun fromDevice(device: Device): FavoriteDevice =
            FavoriteDevice(
                alias = device.alias,
                fingerprint = device.fingerprint,
                ip = device.ip,
                port = device.port,
                protocol = device.protocol,
                deviceModel = device.deviceModel,
                deviceType = device.deviceType,
                download = device.download,
            )
    }
}

class FavoriteStore(
    file: File,
    private val maxItems: Int = DEFAULT_MAX_ITEMS,
    json: Json = AppJson.default,
) {
    private val store =
        JsonFileStore(
            file = file,
            serializer = FavoriteDevice.serializer(),
            maxItems = maxItems,
            json = json,
        )

    fun load(): List<FavoriteDevice> = store.load()

    fun persist(items: List<FavoriteDevice>) = store.persist(items)

    fun isFavorite(device: Device): Boolean {
        val current = load()
        return current.any { it.matches(device) }
    }

    @Synchronized
    fun toggle(device: Device): List<FavoriteDevice> {
        val current = load()
        val index = current.indexOfFirst { it.matches(device) }
        val updated =
            if (index >= 0) {
                current.filterNot { it.matches(device) }
            } else {
                (listOf(FavoriteDevice.fromDevice(device)) + current).take(maxItems)
            }
        persist(updated)
        return updated
    }

    @Synchronized
    fun remove(device: Device): List<FavoriteDevice> {
        val current = load()
        val updated = current.filterNot { it.matches(device) }
        persist(updated)
        return updated
    }

    /**
     * 将在线设备（如扫描升级为 `https`、或 IP/端口变化）同步到已收藏记录。
     * 仅在条目存在且有实质变更时落盘并返回最新列表，未命中或无变化返回 `null`。
     */
    @Synchronized
    fun syncFromDevice(device: Device): List<FavoriteDevice>? {
        val current = load()
        val index = current.indexOfFirst { it.matches(device) }
        if (index < 0) return null
        val existing = current[index]
        val merged = existing.mergedWith(device)
        if (merged == existing) return null
        val updated = current.toMutableList().apply { set(index, merged) }
        persist(updated)
        return updated
    }

    companion object {
        const val DEFAULT_MAX_ITEMS = 20
        const val FILENAME = "favorite_devices.json"
    }
}
