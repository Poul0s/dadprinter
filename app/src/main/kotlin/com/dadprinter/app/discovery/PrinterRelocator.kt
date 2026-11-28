package com.dadprinter.app.discovery

import android.util.Log
import com.dadprinter.app.data.PrinterPreferencesRepository
import com.dadprinter.app.data.SavedPrinter
import com.dadprinter.core.ipp.IppPrinterClient
import com.dadprinter.core.model.DiscoveredPrinter
import com.dadprinter.core.model.PrinterIdentity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Finds the saved printer again when its address stops answering: home routers (Livebox, Freebox,
 * Bbox…) regularly hand out a new IP address to the printer after a restart.
 *
 * The printer is recognised by its IPP `printer-uuid` (also advertised in mDNS as TXT "UUID"),
 * so a neighbour's printer of the same model is never picked. Printers saved by v1.0.x, which have
 * no uuid yet, fall back to their advertised name / model.
 */
class PrinterRelocator(
    private val discovery: HybridPrinterDiscovery,
    private val ippClient: IppPrinterClient,
    private val preferences: PrinterPreferencesRepository
) {
    private val mutex = Mutex()

    /**
     * @return the saved printer with its new address, or null when it was not found on the Wi-Fi
     * (switched off, other network…) or is still at the same address.
     */
    suspend fun relocate(printer: SavedPrinter, timeoutMs: Long = SEARCH_TIMEOUT_MS): SavedPrinter? = mutex.withLock {
        val current = preferences.getCurrentPreferences().savedPrinter ?: return null
        if (current.id != printer.id) return null
        // Another screen/job may have relocated it while we were waiting for the lock
        if (current.uri != printer.uri) return current

        val verified = HashSet<String>()
        val found = withTimeoutOrNull(timeoutMs) {
            discovery.discoverPrinters(includeSubnetScan = true)
                .mapNotNull { list ->
                    var match: DiscoveredPrinter? = null
                    for (candidate in list) {
                        if (candidate.uri == current.uri) continue
                        if (isSamePrinter(current, candidate, verified)) {
                            match = candidate
                            break
                        }
                    }
                    match
                }
                .first()
        } ?: return null

        Log.i(TAG, "Printer moved: ${current.uri} -> ${found.uri}")
        preferences.updatePrinterLocation(found)
        preferences.getCurrentPreferences().savedPrinter
    }

    private suspend fun isSamePrinter(saved: SavedPrinter, candidate: DiscoveredPrinter, verified: MutableSet<String>): Boolean {
        val savedUuid = PrinterIdentity.normalizeUuid(saved.uuid)
            ?: return PrinterIdentity.legacyMatch(saved.name, saved.makeAndModel, candidate)
        if (candidate.uuid != null) return PrinterIdentity.sameUuid(savedUuid, candidate.uuid)
        // The candidate did not advertise its uuid: ask it directly (once per address)
        if (!verified.add(candidate.uri)) return false
        val caps = withContext(Dispatchers.IO) { runCatching { ippClient.getCapabilities(candidate.uri) }.getOrNull() }
        return PrinterIdentity.sameUuid(savedUuid, caps?.uuid)
    }

    private companion object {
        const val TAG = "DadPrinter"
        const val SEARCH_TIMEOUT_MS = 25_000L
    }
}
