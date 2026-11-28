package com.dadprinter.app.pipeline

import android.content.Context
import android.net.wifi.WifiManager
import android.os.PowerManager
import android.util.Log

/**
 * Keeps the CPU and the Wi-Fi radio awake while a document is prepared and sent.
 *
 * Real case (HP ENVY 5000, Nov 2026): a phone that fell asleep in the middle of an upload left a job at
 * 0 bytes received in the printer's queue. The printer waited for the rest for two weeks, refused every
 * other document, ignored Cancel-Job and had to be switched off and on.
 */
class PrintKeepAwake private constructor(
    private val wakeLock: PowerManager.WakeLock?,
    private val wifiLock: WifiManager.WifiLock?
) {
    fun release() {
        runCatching { if (wifiLock?.isHeld == true) wifiLock.release() }
        runCatching { if (wakeLock?.isHeld == true) wakeLock.release() }
    }

    companion object {
        /** Safety net only: the locks are released as soon as the job ends */
        private const val MAX_HOLD_MS = 10L * 60L * 1000L

        fun acquire(context: Context): PrintKeepAwake {
            val app = context.applicationContext
            val wakeLock = runCatching {
                (app.getSystemService(Context.POWER_SERVICE) as PowerManager)
                    .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "DadPrinter:print")
                    .apply { setReferenceCounted(false); acquire(MAX_HOLD_MS) }
            }.onFailure { Log.w("DadPrinter", "Wake lock unavailable", it) }.getOrNull()
            val wifiLock = runCatching {
                @Suppress("DEPRECATION") // Still the only mode that keeps Wi-Fi fully on with the screen off
                (app.getSystemService(Context.WIFI_SERVICE) as WifiManager)
                    .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "DadPrinter:print")
                    .apply { setReferenceCounted(false); acquire() }
            }.onFailure { Log.w("DadPrinter", "Wi-Fi lock unavailable", it) }.getOrNull()
            return PrintKeepAwake(wakeLock, wifiLock)
        }
    }
}
