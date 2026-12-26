package org.localsend.miuix.ui.util

private const val LOOPBACK_IP = "127.0.0.1"

internal fun resolveLocalIpSelection(
    selectedIp: String,
    localIps: List<String>,
): String = selectedIp.takeIf { it in localIps } ?: localIps.firstOrNull() ?: LOOPBACK_IP
