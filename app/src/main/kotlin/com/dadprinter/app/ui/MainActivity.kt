package com.dadprinter.app.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.dadprinter.app.DadPrinterApplication
import com.dadprinter.app.data.SavedPrinter
import com.dadprinter.app.render.RichDocumentPdfRenderer
import com.dadprinter.app.service.PrintJobForegroundService
import com.dadprinter.app.ui.home.HomeScreen
import com.dadprinter.app.ui.onboarding.PrinterSetupScreen
import com.dadprinter.app.ui.settings.SettingsScreen
import com.dadprinter.app.ui.share.SharePrintActivity
import com.dadprinter.app.ui.theme.DadPrinterTheme
import com.dadprinter.core.model.ColorMode
import com.dadprinter.core.model.PrintOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

private enum class MainRoute {
    HOME,
    SETUP,
    SETTINGS
}

class MainActivity : ComponentActivity() {

    private var pendingAction by mutableStateOf<String?>(null)
    private var pendingColorMode by mutableStateOf(ColorMode.MONOCHROME)

    private val documentPicker = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            startActivity(SharePrintActivity.createLaunchIntent(this, listOf(uri), pendingColorMode))
        }
    }

    private val photoPicker = registerForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(maxItems = 20)
    ) { uris: List<Uri> ->
        if (uris.isNotEmpty()) {
            startActivity(SharePrintActivity.createLaunchIntent(this, uris, ColorMode.COLOR))
        }
    }

    private val notifPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* Optional notification permission */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestNotificationPermissionIfNeeded()
        pendingAction = intent?.action
        pendingColorMode = runCatching {
            ColorMode.valueOf(intent?.getStringExtra(SharePrintActivity.EXTRA_COLOR_MODE) ?: "")
        }.getOrDefault(ColorMode.MONOCHROME)

        val app = application as DadPrinterApplication

        setContent {
            DadPrinterTheme {
                val prefs by app.container.preferencesRepository.preferencesFlow.collectAsState(initial = null)
                var route by remember { mutableStateOf<MainRoute?>(null) }

                val currentPrefs = prefs
                if (currentPrefs == null) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                } else {
                    val activeRoute = route ?: if (currentPrefs.savedPrinter == null) MainRoute.SETUP else MainRoute.HOME

                    // First launch: pin the SETUP route, otherwise saving the printer would instantly
                    // switch to HOME and skip the "Imprimante prête !" step (test page + print-menu tip).
                    LaunchedEffect(Unit) {
                        if (route == null && currentPrefs.savedPrinter == null) route = MainRoute.SETUP
                    }

                    // Handle deep-link actions from Glance Widget & Quick Settings Tile
                    LaunchedEffect(pendingAction, currentPrefs.savedPrinter) {
                        val action = pendingAction
                        if (action != null && currentPrefs.savedPrinter != null) {
                            pendingAction = null
                            when (action) {
                                ACTION_PICK_DOCUMENT -> launchDocumentPicker()
                                ACTION_PICK_PHOTO -> launchPhotoPicker()
                            }
                        }
                    }

                    when (activeRoute) {
                        MainRoute.SETUP -> PrinterSetupScreen(
                            container = app.container,
                            canNavigateBack = currentPrefs.savedPrinter != null,
                            onBack = { route = MainRoute.HOME },
                            onSetupFinished = { route = MainRoute.HOME },
                            onPrintTestPage = { savedPrinter -> printTestPage(app, savedPrinter) }
                        )

                        MainRoute.HOME -> HomeScreen(
                            container = app.container,
                            prefs = currentPrefs,
                            onPickDocument = { launchDocumentPicker(ColorMode.MONOCHROME) },
                            onPickPhoto = { launchPhotoPicker() },
                            onPrintTestPage = { savedPrinter -> printTestPage(app, savedPrinter) },
                            onOpenSettings = { route = MainRoute.SETTINGS },
                            onOpenPrinterSetup = { route = MainRoute.SETUP }
                        )

                        MainRoute.SETTINGS -> SettingsScreen(
                            container = app.container,
                            prefs = currentPrefs,
                            onBack = { route = MainRoute.HOME },
                            onChangePrinter = { route = MainRoute.SETUP },
                            onPrintTestPage = { savedPrinter -> printTestPage(app, savedPrinter) }
                        )
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        pendingAction = intent.action
        pendingColorMode = runCatching {
            ColorMode.valueOf(intent.getStringExtra(SharePrintActivity.EXTRA_COLOR_MODE) ?: "")
        }.getOrDefault(ColorMode.MONOCHROME)
    }

    private fun launchDocumentPicker(colorMode: ColorMode = pendingColorMode) {
        pendingColorMode = colorMode
        documentPicker.launch(
            arrayOf(
                "application/pdf",
                "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                "application/vnd.oasis.opendocument.text",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                "application/vnd.openxmlformats-officedocument.presentationml.presentation",
                "application/msword",
                "application/vnd.ms-excel",
                "application/vnd.ms-powerpoint",
                "application/rtf",
                "text/rtf",
                "text/plain",
                "text/html",
                "text/csv",
                "text/markdown",
                "image/*"
            )
        )
    }

    private fun launchPhotoPicker() {
        photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
    }

    private fun printTestPage(app: DadPrinterApplication, printer: SavedPrinter) {
        Toast.makeText(this, "Envoi de la page de test vers ${printer.displayName}…", Toast.LENGTH_SHORT).show()
        lifecycleScope.launch {
            runCatching {
                val prepared = withContext(Dispatchers.IO) {
                    val outFile = File(cacheDir, "test_page_${UUID.randomUUID()}.pdf")
                    RichDocumentPdfRenderer.generateTestPagePdf(
                        outputFile = outFile,
                        printerName = printer.displayName,
                        printerModel = printer.makeAndModel,
                        printerUri = printer.uri
                    )
                    app.container.renderEngine.prepareFromLocalFile(
                        file = outFile,
                        displayName = "Page de test DadPrinter",
                        mimeHint = "application/pdf"
                    )
                }
                val colorMode = if (printer.colorSupported) ColorMode.COLOR else ColorMode.MONOCHROME
                PrintJobForegroundService.enqueuePrint(
                    context = this@MainActivity,
                    printer = printer,
                    prepared = prepared,
                    options = PrintOptions(
                        colorMode = colorMode,
                        copies = 1,
                        jobName = "Page de test DadPrinter"
                    ),
                    cleanupOnFailure = true
                )
            }.onFailure { err ->
                Toast.makeText(
                    this@MainActivity,
                    "Impossible de créer la page de test : ${err.message}",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    companion object {
        const val ACTION_PICK_DOCUMENT = "com.dadprinter.app.ACTION_PICK_DOCUMENT"
        const val ACTION_PICK_PHOTO = "com.dadprinter.app.ACTION_PICK_PHOTO"
    }
}
