package com.dadprinter.app.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.dadprinter.core.ipp.CertificateFingerprintStore
import com.dadprinter.core.model.ColorMode
import com.dadprinter.core.model.DiscoveredPrinter
import com.dadprinter.core.model.DiscoverySource
import com.dadprinter.core.model.PrinterIdentity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking

private val Context.dadPrinterDataStore: DataStore<Preferences> by preferencesDataStore(name = "dadprinter_prefs")

data class SavedPrinter(
    val id: String,
    val name: String,
    val displayName: String,
    val uri: String,
    val host: String,
    val port: Int,
    val scheme: String,
    val path: String,
    val makeAndModel: String,
    val colorSupported: Boolean,
    val duplexSupported: Boolean,
    /** printer-uuid: lets DadPrinter find the printer again when the box gives it a new IP address */
    val uuid: String? = null
) {
    fun toDiscovered(): DiscoveredPrinter = DiscoveredPrinter(
        id = id,
        name = name,
        displayName = displayName,
        uri = uri,
        host = host,
        port = port,
        scheme = scheme,
        path = path,
        makeAndModel = makeAndModel,
        colorSupported = colorSupported,
        duplexSupported = duplexSupported,
        discoverySource = DiscoverySource.MANUAL_IP,
        uuid = uuid
    )
}

data class PrintHistoryEntry(
    val timestampMs: Long,
    val documentName: String,
    val colorMode: ColorMode,
    val pageCount: Int,
    val copies: Int,
    val success: Boolean,
    val messageFr: String
)

data class AppPreferences(
    val savedPrinter: SavedPrinter? = null,
    val instantSharePrint: Boolean = false,
    val defaultDuplexEnabled: Boolean = false,
    val onboardingCompleted: Boolean = false,
    val recentHistory: List<PrintHistoryEntry> = emptyList()
)

class PrinterPreferencesRepository(private val context: Context) : CertificateFingerprintStore {

    private object Keys {
        val PRINTER_ID = stringPreferencesKey("printer_id")
        val PRINTER_NAME = stringPreferencesKey("printer_name")
        val PRINTER_DISPLAY_NAME = stringPreferencesKey("printer_display_name")
        val PRINTER_URI = stringPreferencesKey("printer_uri")
        val PRINTER_HOST = stringPreferencesKey("printer_host")
        val PRINTER_PORT = intPreferencesKey("printer_port")
        val PRINTER_SCHEME = stringPreferencesKey("printer_scheme")
        val PRINTER_PATH = stringPreferencesKey("printer_path")
        val PRINTER_MODEL = stringPreferencesKey("printer_model")
        val PRINTER_COLOR = booleanPreferencesKey("printer_color")
        val PRINTER_DUPLEX = booleanPreferencesKey("printer_duplex")
        val PRINTER_UUID = stringPreferencesKey("printer_uuid")

        val INSTANT_SHARE_PRINT = booleanPreferencesKey("instant_share_print")
        val DEFAULT_DUPLEX = booleanPreferencesKey("default_duplex")
        val ONBOARDING_COMPLETED = booleanPreferencesKey("onboarding_completed")
        val HISTORY_BLOB = stringPreferencesKey("history_blob")
    }

    val preferencesFlow: Flow<AppPreferences> = context.dadPrinterDataStore.data.map { prefs ->
        val uri = prefs[Keys.PRINTER_URI]
        val printer = if (!uri.isNullOrBlank()) {
            SavedPrinter(
                id = prefs[Keys.PRINTER_ID] ?: uri,
                name = prefs[Keys.PRINTER_NAME] ?: "Imprimante",
                displayName = prefs[Keys.PRINTER_DISPLAY_NAME] ?: prefs[Keys.PRINTER_NAME] ?: "Mon imprimante",
                uri = uri,
                host = prefs[Keys.PRINTER_HOST] ?: "",
                port = prefs[Keys.PRINTER_PORT] ?: 631,
                scheme = prefs[Keys.PRINTER_SCHEME] ?: "ipp",
                path = prefs[Keys.PRINTER_PATH] ?: "/ipp/print",
                makeAndModel = prefs[Keys.PRINTER_MODEL] ?: "",
                colorSupported = prefs[Keys.PRINTER_COLOR] ?: true,
                duplexSupported = prefs[Keys.PRINTER_DUPLEX] ?: false,
                uuid = prefs[Keys.PRINTER_UUID]
            )
        } else {
            null
        }
        AppPreferences(
            savedPrinter = printer,
            instantSharePrint = prefs[Keys.INSTANT_SHARE_PRINT] ?: false,
            defaultDuplexEnabled = prefs[Keys.DEFAULT_DUPLEX] ?: false,
            onboardingCompleted = prefs[Keys.ONBOARDING_COMPLETED] ?: (printer != null),
            recentHistory = decodeHistory(prefs[Keys.HISTORY_BLOB].orEmpty())
        )
    }

    suspend fun getCurrentPreferences(): AppPreferences = preferencesFlow.first()

    suspend fun savePrinter(printer: DiscoveredPrinter, customDisplayName: String? = null) {
        context.dadPrinterDataStore.edit { prefs ->
            prefs[Keys.PRINTER_ID] = printer.id
            prefs[Keys.PRINTER_NAME] = printer.name
            prefs[Keys.PRINTER_DISPLAY_NAME] = (customDisplayName?.trim()?.takeIf { it.isNotEmpty() })
                ?: printer.displayName
            prefs[Keys.PRINTER_URI] = printer.uri
            prefs[Keys.PRINTER_HOST] = printer.host
            prefs[Keys.PRINTER_PORT] = printer.port
            prefs[Keys.PRINTER_SCHEME] = printer.scheme
            prefs[Keys.PRINTER_PATH] = printer.path
            prefs[Keys.PRINTER_MODEL] = printer.makeAndModel ?: printer.name
            prefs[Keys.PRINTER_COLOR] = printer.colorSupported
            prefs[Keys.PRINTER_DUPLEX] = printer.duplexSupported
            val uuid = PrinterIdentity.normalizeUuid(printer.uuid)
            if (uuid != null) prefs[Keys.PRINTER_UUID] = uuid else prefs.remove(Keys.PRINTER_UUID)
            prefs[Keys.ONBOARDING_COMPLETED] = true
        }
    }

    /**
     * The saved printer answered at a new address (DHCP change): keep its id, custom name and
     * settings, only move the network location.
     */
    suspend fun updatePrinterLocation(found: DiscoveredPrinter) {
        context.dadPrinterDataStore.edit { prefs ->
            if (prefs[Keys.PRINTER_URI].isNullOrBlank()) return@edit
            prefs[Keys.PRINTER_URI] = found.uri
            prefs[Keys.PRINTER_HOST] = found.host
            prefs[Keys.PRINTER_PORT] = found.port
            prefs[Keys.PRINTER_SCHEME] = found.scheme
            prefs[Keys.PRINTER_PATH] = found.path
            PrinterIdentity.normalizeUuid(found.uuid)?.let { prefs[Keys.PRINTER_UUID] = it }
        }
    }

    /** Printers saved by v1.0.x have no uuid yet: record it the first time the printer answers. */
    suspend fun rememberPrinterUuid(printerUri: String, uuid: String?) {
        val normalized = PrinterIdentity.normalizeUuid(uuid) ?: return
        context.dadPrinterDataStore.edit { prefs ->
            if (prefs[Keys.PRINTER_URI] == printerUri && prefs[Keys.PRINTER_UUID] == null) {
                prefs[Keys.PRINTER_UUID] = normalized
            }
        }
    }

    suspend fun renamePrinter(newDisplayName: String) {
        val clean = newDisplayName.trim()
        if (clean.isEmpty()) return
        context.dadPrinterDataStore.edit { prefs ->
            prefs[Keys.PRINTER_DISPLAY_NAME] = clean
        }
    }

    suspend fun clearPrinter() {
        context.dadPrinterDataStore.edit { prefs ->
            prefs.remove(Keys.PRINTER_ID)
            prefs.remove(Keys.PRINTER_NAME)
            prefs.remove(Keys.PRINTER_DISPLAY_NAME)
            prefs.remove(Keys.PRINTER_URI)
            prefs.remove(Keys.PRINTER_HOST)
            prefs.remove(Keys.PRINTER_PORT)
            prefs.remove(Keys.PRINTER_SCHEME)
            prefs.remove(Keys.PRINTER_PATH)
            prefs.remove(Keys.PRINTER_MODEL)
            prefs.remove(Keys.PRINTER_COLOR)
            prefs.remove(Keys.PRINTER_DUPLEX)
            prefs.remove(Keys.PRINTER_UUID)
        }
    }

    suspend fun setInstantSharePrint(enabled: Boolean) {
        context.dadPrinterDataStore.edit { prefs ->
            prefs[Keys.INSTANT_SHARE_PRINT] = enabled
        }
    }

    suspend fun setDefaultDuplexEnabled(enabled: Boolean) {
        context.dadPrinterDataStore.edit { prefs ->
            prefs[Keys.DEFAULT_DUPLEX] = enabled
        }
    }

    suspend fun addHistoryEntry(entry: PrintHistoryEntry) {
        context.dadPrinterDataStore.edit { prefs ->
            val current = decodeHistory(prefs[Keys.HISTORY_BLOB].orEmpty()).toMutableList()
            current.add(0, entry)
            prefs[Keys.HISTORY_BLOB] = encodeHistory(current.take(10))
        }
    }

    // TOFU TLS fingerprint store (called synchronously from SSL TrustManager on IO threads)
    override fun getFingerprint(hostKey: String): String? = runBlocking {
        val key = stringPreferencesKey("tls_fp_${hostKey.replace(Regex("[^a-zA-Z0-9._-]"), "_")}")
        context.dadPrinterDataStore.data.first()[key]
    }

    override fun saveFingerprint(hostKey: String, sha256Hex: String) {
        runBlocking {
            val key = stringPreferencesKey("tls_fp_${hostKey.replace(Regex("[^a-zA-Z0-9._-]"), "_")}")
            context.dadPrinterDataStore.edit { it[key] = sha256Hex }
        }
    }

    private fun encodeHistory(entries: List<PrintHistoryEntry>): String =
        entries.joinToString("\n") { e ->
            val safeName = e.documentName.replace("|", " ").replace("\n", " ")
            val safeMsg = e.messageFr.replace("|", " ").replace("\n", " ")
            "${e.timestampMs}|$safeName|${e.colorMode.name}|${e.pageCount}|${e.copies}|${e.success}|$safeMsg"
        }

    private fun decodeHistory(blob: String): List<PrintHistoryEntry> {
        if (blob.isBlank()) return emptyList()
        return blob.lines().mapNotNull { line ->
            val parts = line.split("|")
            if (parts.size < 7) return@mapNotNull null
            PrintHistoryEntry(
                timestampMs = parts[0].toLongOrNull() ?: return@mapNotNull null,
                documentName = parts[1],
                colorMode = runCatching { ColorMode.valueOf(parts[2]) }.getOrDefault(ColorMode.MONOCHROME),
                pageCount = parts[3].toIntOrNull() ?: 1,
                copies = parts[4].toIntOrNull() ?: 1,
                success = parts[5].toBooleanStrictOrNull() ?: false,
                messageFr = parts[6]
            )
        }
    }
}
