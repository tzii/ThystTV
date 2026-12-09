package com.github.andreyasadchy.xtra.ui.settings

internal object ProxySettingsSummary {
    fun hasHttpProxyEndpoint(host: String?, port: String?): Boolean {
        if (host.isNullOrBlank()) return false
        val parsedPort = port?.trim()?.toIntOrNull() ?: return false
        return parsedPort in 1..65535
    }
}
