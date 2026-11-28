package com.dadprinter.app

import android.app.Application
import com.dadprinter.app.data.PrinterPreferencesRepository
import com.dadprinter.app.discovery.HybridPrinterDiscovery
import com.dadprinter.app.discovery.PrinterRelocator
import com.dadprinter.app.pipeline.PrintJobOrchestrator
import com.dadprinter.app.render.DocumentRenderEngine
import com.dadprinter.app.shortcuts.DirectShareManager
import com.dadprinter.core.ipp.IppPrinterClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class AppContainer(application: Application) {
    val preferencesRepository = PrinterPreferencesRepository(application)
    val ippClient = IppPrinterClient(fingerprintStore = preferencesRepository, timeoutMs = 15_000L)
    val discovery = HybridPrinterDiscovery(application, ippClient)
    val printerRelocator = PrinterRelocator(discovery, ippClient, preferencesRepository)
    val renderEngine = DocumentRenderEngine(application)
    val orchestrator = PrintJobOrchestrator(application, ippClient, renderEngine, preferencesRepository, printerRelocator)
    val directShareManager = DirectShareManager(application)
}

class DadPrinterApplication : Application() {

    lateinit var container: AppContainer
        private set

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        appScope.launch {
            container.renderEngine.cleanupStaleCache()
            val prefs = container.preferencesRepository.preferencesFlow.first()
            container.directShareManager.publishShareContacts(prefs.savedPrinter)
        }
    }
}
