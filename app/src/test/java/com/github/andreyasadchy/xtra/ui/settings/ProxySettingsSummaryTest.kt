package com.github.andreyasadchy.xtra.ui.settings

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProxySettingsSummaryTest {

    @Test fun `requires both host and valid port`() {
        assertFalse(ProxySettingsSummary.hasHttpProxyEndpoint(null, null))
        assertFalse(ProxySettingsSummary.hasHttpProxyEndpoint("", "8080"))
        assertFalse(ProxySettingsSummary.hasHttpProxyEndpoint("   ", "8080"))
        assertFalse(ProxySettingsSummary.hasHttpProxyEndpoint("127.0.0.1", null))
        assertFalse(ProxySettingsSummary.hasHttpProxyEndpoint("127.0.0.1", ""))
        assertFalse(ProxySettingsSummary.hasHttpProxyEndpoint("127.0.0.1", "0"))
        assertFalse(ProxySettingsSummary.hasHttpProxyEndpoint("127.0.0.1", "65536"))
        assertFalse(ProxySettingsSummary.hasHttpProxyEndpoint("127.0.0.1", "abc"))
    }

    @Test fun `accepts valid host and port range`() {
        assertTrue(ProxySettingsSummary.hasHttpProxyEndpoint("127.0.0.1", "8080"))
        assertTrue(ProxySettingsSummary.hasHttpProxyEndpoint("proxy.example.net", " 1 "))
        assertTrue(ProxySettingsSummary.hasHttpProxyEndpoint("proxy.example.net", "65535"))
    }
}
