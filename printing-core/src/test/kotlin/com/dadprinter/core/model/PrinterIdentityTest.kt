package com.dadprinter.core.model

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PrinterIdentityTest {

    private fun candidate(name: String, model: String?, uuid: String? = null) = DiscoveredPrinter(
        id = "192.168.1.57:631/ipp/print", name = name, displayName = name,
        uri = "ipp://192.168.1.57:631/ipp/print", host = "192.168.1.57", port = 631,
        scheme = "ipp", path = "/ipp/print", makeAndModel = model, uuid = uuid
    )

    @Test
    fun `IPP urn uuid and mDNS TXT uuid identify the same printer`() {
        assertEquals("3c2af5e2-1b7d", PrinterIdentity.normalizeUuid(" urn:uuid:3C2AF5E2-1B7D "))
        assertTrue(PrinterIdentity.sameUuid("urn:uuid:3C2AF5E2-1B7D-4E0B", "3c2af5e2-1b7d-4e0b"))
        assertFalse(PrinterIdentity.sameUuid("urn:uuid:3C2AF5E2-1B7D-4E0B", "3c2af5e2-1b7d-ffff"))
        assertFalse(PrinterIdentity.sameUuid(null, null))
        assertNull(PrinterIdentity.normalizeUuid("urn:uuid:"))
    }

    @Test
    fun `printers saved before uuids are matched by service name or model`() {
        assertTrue(PrinterIdentity.legacyMatch("HP ENVY 6000 series [ACA497]", "", candidate("hp envy 6000 series [aca497]", null)))
        assertTrue(PrinterIdentity.legacyMatch("HPACA497", "HP ENVY 6000 series", candidate("HP ENVY 6000 series [ACA497]", "HP ENVY 6000 series")))
        assertFalse(PrinterIdentity.legacyMatch("HP ENVY 6000 series [ACA497]", "HP ENVY 6000 series", candidate("Canon TS5050", "Canon TS5000 series")))
    }
}
