package fr.kobrax.remote

import org.junit.Assert.*
import org.junit.Test

class SlicerConnectionTest {
    @Test fun automaticallyConfiguredBeforeAnySlice() {
        val base = SlicerConnection.base("", "http://192.168.50.10:80")
        assertEquals("http://192.168.50.10:8098", base)
        assertTrue(SlicerConnection.configured(base, true))
        assertFalse(SlicerConnection.configured(base, false))
    }

    @Test fun legacySavedAddressAndExplicitAddressArePreserved() {
        assertEquals("http://100.64.10.2:8098", SlicerConnection.base("http://100.64.10.2:8098", "http://100.90.10.3:80"))
        assertEquals("https://10.0.0.5:8098", SlicerConnection.base(" https://10.0.0.5:8098/ ", "http://192.168.50.10"))
    }

    @Test fun doesNotAllowCredentialsPublicDestinationsOrWrongPort() {
        val forbidden = listOf("https://example.com:8098", "http://8.8.8.8:8098", "http://100.128.0.1:8098",
            "http://192.168.50.10:80", "http://user@192.168.50.10:8098", "http://192.168.50.10:8098/path",
            "http://192.168.50.10:8098?x=1", "http://192.168.050.10:8098")
        for (address in forbidden) {
            assertFalse(address, SlicerConnection.allowed(address))
            assertFalse(address, SlicerConnection.configured(address, true))
        }
        assertEquals("", SlicerConnection.base("", "https://example.com"))
        assertEquals("", SlicerConnection.base("", ""))
    }
    @Test fun directAddonUsesHttpEvenWhenHaUsesHttps() {
        assertEquals("http://100.90.10.3:8098", SlicerConnection.automatic("https://100.90.10.3:443"))
        assertEquals("https://100.90.10.3:8098", SlicerConnection.base("https://100.90.10.3:8098", "https://100.90.10.3:443"))
        assertEquals("http://100.90.10.3:8098", SlicerConnection.base("https://100.90.10.3:8098", "https://100.90.10.3:443", false))
        assertEquals("https://100.90.10.3:8098", SlicerConnection.base("https://100.90.10.3:8098", "https://100.90.10.3:443", true))
        assertEquals("http://100.64.10.2:8098", SlicerConnection.base("http://100.64.10.2:8098", "http://100.90.10.3", true))
        assertEquals("", SlicerConnection.automatic("https://public.example.com"))
        assertEquals("", SlicerConnection.automatic("http://user@192.168.1.2"))
    }
    @Test fun derivedAddressMigratesWhenHaChangesAndExplicitOverridePersists() {
        val old = "http://192.168.1.10:80"; val new = "http://192.168.1.20:80"
        assertEquals("", SlicerConnection.afterHaChange("http://192.168.1.10:8098", old, new, false))
        assertEquals("", SlicerConnection.afterHaChange("https://192.168.1.10:8098", old, new, false))
        assertEquals("http://192.168.1.10:8098", SlicerConnection.afterHaChange("http://192.168.1.10:8098", old, new, true))
        assertEquals("http://192.168.1.10:8098", SlicerConnection.afterHaChange("http://192.168.1.10:8098", old, new, null))
        assertEquals("https://192.168.1.10:8098", SlicerConnection.afterHaChange("https://192.168.1.10:8098", old, new, null))
        assertEquals("http://192.168.1.40:8098", SlicerConnection.afterHaChange("http://192.168.1.40:8098", old, new, false))
        assertEquals("http://192.168.1.20:8098", SlicerConnection.base("", new))
    }
}
