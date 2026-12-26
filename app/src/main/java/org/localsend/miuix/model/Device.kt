package org.localsend.miuix.model

import kotlinx.serialization.Serializable
import org.localsend.miuix.core.NetworkConstants

// 枚举项须与 LocalSend 协议中的设备类型字面量一致，且 kotlinx.serialization 按枚举项名序列化，故保持小写
@Serializable
@Suppress("ktlint:standard:enum-entry-name-case")
enum class DeviceType(
    val value: String,
) {
    mobile("mobile"),
    tablet("tablet"),
    desktop("desktop"),
    web("web"),
    headless("headless"),
    server("server"),
    ;

    companion object {
        fun fromString(str: String?): DeviceType = entries.firstOrNull { it.value.equals(str, ignoreCase = true) } ?: desktop
    }
}

@Serializable
data class DeviceDto(
    val alias: String,
    val version: String = "2.2",
    val deviceModel: String? = null,
    val deviceType: String? = "desktop",
    val fingerprint: String,
    val port: Int = NetworkConstants.DEFAULT_PORT,
    val protocol: String = "http",
    val download: Boolean = false,
    val announce: Boolean? = null,
)

data class Device(
    val alias: String,
    val version: String = "2.2",
    val deviceModel: String? = null,
    val deviceType: DeviceType = DeviceType.mobile,
    val fingerprint: String,
    val port: Int = NetworkConstants.DEFAULT_PORT,
    val protocol: String = "http",
    val download: Boolean = false,
    val ip: String,
    val alternateIps: List<String> = emptyList(),
    val lastSeen: Long = System.currentTimeMillis(),
) {
    val allIps: List<String>
        get() = (listOf(ip) + alternateIps).distinct()

    fun toDto(announce: Boolean? = null): DeviceDto =
        DeviceDto(
            alias = alias,
            version = version,
            deviceModel = deviceModel,
            deviceType = deviceType.value,
            fingerprint = fingerprint,
            port = port,
            protocol = protocol,
            download = download,
            announce = announce,
        )

    fun matches(other: Device): Boolean =
        isSameDevice(
            leftFingerprint = fingerprint,
            leftIp = ip,
            leftPort = port,
            rightFingerprint = other.fingerprint,
            rightIp = other.ip,
            rightPort = other.port,
        )

    /** 列表 key 使用的身份串，与 [matches] 判定一致。 */
    val identityKey: String
        get() = deviceIdentityKey(fingerprint, ip, port)

    val url: String
        get() {
            val urlHost =
                when {
                    ip.startsWith("[") && ip.endsWith("]") -> ip
                    ':' in ip -> "[$ip]"
                    else -> ip
                }
            return "$protocol://$urlHost:$port"
        }

    /** UI 展示的摘要信息：`ip:port • model`（或未指定 model 时为 deviceType.value）。 */
    val displaySummary: String
        get() = "$ip:$port • ${deviceModel ?: deviceType.value}"

    fun displaySummaryWithExtra(extra: String = ""): String = "$ip:$port$extra • ${deviceModel ?: deviceType.value}"

    companion object {
        fun fromDto(
            dto: DeviceDto,
            ip: String,
        ): Device =
            Device(
                alias = dto.alias,
                version = dto.version,
                deviceModel = dto.deviceModel,
                deviceType = DeviceType.fromString(dto.deviceType),
                fingerprint = dto.fingerprint,
                port = dto.port,
                protocol = dto.protocol,
                download = dto.download,
                ip = ip,
                lastSeen = System.currentTimeMillis(),
            )
    }
}
