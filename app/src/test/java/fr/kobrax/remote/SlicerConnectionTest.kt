package fr.kobrax.remote

import org.junit.Assert.*
import org.junit.Test

class SlicerConnectionTest {
    @Test fun automaticallyConfiguredBeforeAnySlice() {
        val base = SlicerConnection.base("", "http://192.168.1.29:80")
        assertEquals("http://192.168.1.29:8098", base)
        assertTrue(SlicerConnection.configured(base, true))
        assertFalse(SlicerConnection.configured(base, false))
    }

    @Test fun legacyDefaultUsesCurrentHostAndExplicitAddressIsPreserved() {
        assertEquals("http://100.90.10.3:8098", SlicerConnection.base("http://100.119.86.121:8098", "http://100.90.10.3:80"))
        assertEquals("https://10.0.0.5:8098", SlicerConnection.base(" https://10.0.0.5:8098/ ", "http://192.168.1.29"))
    }

    @Test fun doesNotAllowCredentialsPublicDestinationsOrWrongPort() {
        val forbidden = listOf("https://example.com:8098", "http://8.8.8.8:8098", "http://100.128.0.1:8098",
            "http://192.168.1.29:80", "http://user@192.168.1.29:8098", "http://192.168.1.29:8098/path",
            "http://192.168.1.29:8098?x=1", "http://192.168.01.29:8098")
        for (address in forbidden) {
            assertFalse(address, SlicerConnection.allowed(address))
            assertFalse(address, SlicerConnection.configured(address, true))
        }
        assertEquals("", SlicerConnection.base("", "https://example.com"))
        assertEquals("", SlicerConnection.base("", ""))
    }
}
