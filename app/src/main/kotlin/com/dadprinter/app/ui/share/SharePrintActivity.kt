package com.dadprinter.app.ui.share

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import com.dadprinter.app.ui.theme.DadIcons
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.pm.ShortcutManagerCompat
import com.dadprinter.app.DadPrinterApplication
import com.dadprinter.app.data.AppPreferences
import com.dadprinter.app.pipeline.PrintProgress
import com.dadprinter.app.render.PreparedPrintDocument
import com.dadprinter.app.service.PrintJobForegroundService
import com.dadprinter.app.shortcuts.DirectShareManager
import com.dadprinter.app.ui.MainActivity
import com.dadprinter.app.ui.theme.DadColors
import com.dadprinter.app.ui.theme.DadPrinterTheme
import com.dadprinter.core.model.ColorMode
import com.dadprinter.core.model.DuplexMode
import com.dadprinter.core.model.PrintOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * Lightweight, fast-booting overlay Activity handling:
 * 1. Direct Share "contacts" ("Imprimer N&B" / "Imprimer Couleur")
 * 2. MIUI-safe Activity Aliases (ShareBwAlias / ShareColorAlias)
 * 3. "Open With" (ACTION_VIEW)
 * 4. Documents/Photos chosen from DadPrinter Home/Widget/Quick Tile
 *
 * Honors the Settings toggle `instantSharePrint`:
 * - OFF (default): clean preview + copies + duplex + giant green IMPRIMER button
 * - ON: automatic print after a 3-second cancellable countdown
 */
class SharePrintActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val app = application as DadPrinterApplication
        val initialColorMode = resolveRequestedColorMode(intent)
        val incomingUris = extractIncomingUris(intent)
        val fallbackMime = intent?.type
        val cameFromExternalShare = intent?.action in setOf(Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE)

        setContent {
            DadPrinterTheme {
                SharePrintSheet(
                    app = app,
                    incomingUris = incomingUris,
                    fallbackMime = fallbackMime,
                    initialColorMode = initialColorMode,
                    cameFromExternalShare = cameFromExternalShare,
                    onOpenSetup = {
                        startActivity(
                            Intent(this, MainActivity::class.java)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                        )
                        finish()
                    },
                    onClose = { finish() }
                )
            }
        }
    }

    private fun resolveRequestedColorMode(intent: Intent?): ColorMode {
        if (intent == null) return ColorMode.MONOCHROME

        // 1. Direct Share Shortcut ID (Android 10+ Sharing Shortcuts)
        val shortcutId = intent.getStringExtra(ShortcutManagerCompat.EXTRA_SHORTCUT_ID)
        if (shortcutId == DirectShareManager.SHORTCUT_ID_COLOR) return ColorMode.COLOR
        if (shortcutId == DirectShareManager.SHORTCUT_ID_BW) return ColorMode.MONOCHROME

        // 2. Activity Alias component name (MIUI / HyperOS / universal share grid)
        val compName = intent.component?.className.orEmpty()
        if (compName.endsWith("ShareColorAlias")) return ColorMode.COLOR
        if (compName.endsWith("ShareBwAlias")) return ColorMode.MONOCHROME

        // 3. Explicit extra from internal app launch
        val extra = intent.getStringExtra(EXTRA_COLOR_MODE)
        return runCatching { ColorMode.valueOf(extra ?: "") }.getOrDefault(ColorMode.MONOCHROME)
    }

    @Suppress("DEPRECATION")
    private fun extractIncomingUris(intent: Intent?): List<Uri> {
        if (intent == null) return emptyList()
        val uris = mutableListOf<Uri>()
        when (intent.action) {
            Intent.ACTION_SEND -> {
                val uri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM)
                }
                if (uri != null) uris.add(uri)
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                val list = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM)
                }
                if (list != null) uris.addAll(list)
            }
            Intent.ACTION_VIEW -> {
                intent.data?.let { uris.add(it) }
            }
            ACTION_PRINT_URIS -> {
                val list = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableArrayListExtra(EXTRA_URIS, Uri::class.java)
                } else {
                    intent.getParcelableArrayListExtra(EXTRA_URIS)
                }
                if (list != null) uris.addAll(list)
            }
        }
        // Also check ClipData as fallback (some MIUI/Samsung apps put URIs there)
        if (uris.isEmpty()) {
            val clip = intent.clipData
            if (clip != null) {
                for (i in 0 until clip.itemCount) {
                    clip.getItemAt(i).uri?.let { uris.add(it) }
                }
            }
        }
        return uris
    }

    companion object {
        const val EXTRA_COLOR_MODE = "extra_color_mode"
        const val EXTRA_URIS = "extra_uris"
        const val ACTION_PRINT_URIS = "com.dadprinter.app.ACTION_PRINT_URIS"

        fun createLaunchIntent(
            context: Context,
            uris: List<Uri>,
            defaultColorMode: ColorMode = ColorMode.MONOCHROME
        ): Intent = Intent(context, SharePrintActivity::class.java).apply {
            action = ACTION_PRINT_URIS
            putParcelableArrayListExtra(EXTRA_URIS, ArrayList(uris))
            putExtra(EXTRA_COLOR_MODE, defaultColorMode.name)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }
}

@Composable
private fun SharePrintSheet(
    app: DadPrinterApplication,
    incomingUris: List<Uri>,
    fallbackMime: String?,
    initialColorMode: ColorMode,
    cameFromExternalShare: Boolean,
    onOpenSetup: () -> Unit,
    onClose: () -> Unit
) {
    val prefs by app.container.preferencesRepository.preferencesFlow.collectAsState(initial = null)
    val activeServiceState by PrintJobForegroundService.activeState.collectAsState()

    var preparedDoc by remember { mutableStateOf<PreparedPrintDocument?>(null) }
    var prepError by remember { mutableStateOf<String?>(null) }
    var isLoading by remember { mutableStateOf(true) }

    // Saveable: if the Activity is recreated (rotation, dark mode, process restore…) the instant-print
    // countdown must NOT restart and print the same document a second time.
    var selectedColor by rememberSaveable { mutableStateOf(initialColorMode) }
    var copies by rememberSaveable { mutableIntStateOf(1) }
    var duplexEnabled by rememberSaveable { mutableStateOf(false) }

    var launchedJobToken by rememberSaveable { mutableStateOf<String?>(null) }
    var countdownSeconds by remember { mutableIntStateOf(3) }
    var countdownCancelled by rememberSaveable { mutableStateOf(false) }

    // Load and prepare the document immediately off the main thread
    LaunchedEffect(incomingUris) {
        if (incomingUris.isEmpty()) {
            prepError = "Aucun document reçu pour l'impression."
            isLoading = false
            return@LaunchedEffect
        }
        isLoading = true
        runCatching {
            withContext(Dispatchers.IO) {
                app.container.renderEngine.prepareFromUris(incomingUris, fallbackMime)
            }
        }.onSuccess { doc ->
            preparedDoc = doc
            isLoading = false
        }.onFailure { err ->
            prepError = when (err) {
                // Our own messages are already written in plain French for the user
                is UnsupportedOperationException, is IllegalArgumentException ->
                    err.message ?: "Impossible d'ouvrir ce fichier."
                is SecurityException ->
                    "DadPrinter n'a pas le droit d'ouvrir ce fichier. Partagez-le à nouveau depuis l'application d'origine."
                is OutOfMemoryError ->
                    "Ce document est trop lourd pour la mémoire du téléphone."
                else -> "Impossible d'ouvrir ce fichier. Il est peut-être abîmé ou dans un format non pris en charge."
            }
            isLoading = false
        }
    }

    // Apply user's default duplex preference and printer monochrome-only constraint once loaded
    LaunchedEffect(prefs?.defaultDuplexEnabled, prefs?.savedPrinter?.colorSupported) {
        val p = prefs ?: return@LaunchedEffect
        duplexEnabled = p.defaultDuplexEnabled
        if (p.savedPrinter?.colorSupported == false) {
            selectedColor = ColorMode.MONOCHROME
        }
    }

    fun startPrintNow(currentPrefs: AppPreferences, doc: PreparedPrintDocument) {
        val printer = currentPrefs.savedPrinter ?: return
        val effectiveDuplex = if (duplexEnabled && printer.duplexSupported && doc.pageCount > 1) {
            DuplexMode.TWO_SIDED_LONG_EDGE
        } else {
            DuplexMode.ONE_SIDED
        }
        val options = PrintOptions(
            colorMode = selectedColor,
            copies = copies,
            duplexMode = effectiveDuplex,
            jobName = doc.displayName
        )
        launchedJobToken = PrintJobForegroundService.enqueuePrint(
            context = app,
            printer = printer,
            prepared = doc,
            options = options
        )
    }

    // Handle 1-click instant mode (3-second cancellable countdown) ONLY when coming from Share + toggle ON
    val shouldAutoCountdown = cameFromExternalShare &&
        prefs?.instantSharePrint == true &&
        prefs?.savedPrinter != null &&
        preparedDoc != null &&
        launchedJobToken == null &&
        !countdownCancelled

    LaunchedEffect(shouldAutoCountdown) {
        if (!shouldAutoCountdown) return@LaunchedEffect
        countdownSeconds = 3
        while (countdownSeconds > 0) {
            delay(1_000L)
            countdownSeconds--
        }
        val currentPrefs = prefs
        val doc = preparedDoc
        if (currentPrefs != null && doc != null && !countdownCancelled && launchedJobToken == null) {
            startPrintNow(currentPrefs, doc)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.55f))
            .padding(16.dp),
        contentAlignment = Alignment.Center
    ) {
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 700.dp),
            shape = RoundedCornerShape(24.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                // Header
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        DadIcons.Print,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(28.dp)
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = "DadPrinter",
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(onClick = {
                        if (launchedJobToken == null) preparedDoc?.cleanupTempFiles()
                        onClose()
                    }) {
                        Icon(Icons.Default.Close, contentDescription = "Fermer")
                    }
                }

                val currentPrefs = prefs
                val currentJobState = activeServiceState?.takeIf { it.jobToken == launchedJobToken }

                when {
                    currentPrefs == null || isLoading -> {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 28.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(44.dp))
                            Text("Préparation du document…", style = MaterialTheme.typography.titleMedium)
                        }
                    }

                    currentPrefs.savedPrinter == null -> {
                        Text(
                            text = "Aucune imprimante n'est encore configurée.",
                            style = MaterialTheme.typography.titleMedium
                        )
                        Text(
                            text = "Ouvrez DadPrinter une seule fois pour détecter votre imprimante Wi-Fi.",
                            style = MaterialTheme.typography.bodyLarge
                        )
                        Button(
                            onClick = onOpenSetup,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 56.dp),
                            shape = RoundedCornerShape(16.dp)
                        ) {
                            Text("Configurer mon imprimante")
                        }
                    }

                    prepError != null -> {
                        Icon(
                            DadIcons.Error,
                            contentDescription = null,
                            tint = DadColors.ErrorRed,
                            modifier = Modifier
                                .size(44.dp)
                                .align(Alignment.CenterHorizontally)
                        )
                        Text(
                            text = prepError!!,
                            style = MaterialTheme.typography.bodyLarge,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedButton(
                            onClick = onClose,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 52.dp)
                        ) { Text("Fermer") }
                    }

                    currentJobState != null -> {
                        // Live print progress & completion view
                        PrintProgressCard(
                            progress = currentJobState.progress,
                            printerName = currentPrefs.savedPrinter.displayName,
                            onClose = {
                                if (currentJobState.progress !is PrintProgress.Success) {
                                    preparedDoc?.cleanupTempFiles()
                                }
                                PrintJobForegroundService.clearActiveState()
                                onClose()
                            },
                            onRetry = {
                                countdownCancelled = true
                                PrintJobForegroundService.clearActiveState()
                                launchedJobToken = null
                            }
                        )
                    }

                    shouldAutoCountdown && preparedDoc != null -> {
                        // Instant 1-Click Mode countdown view
                        val doc = preparedDoc!!
                        Text(
                            text = "Impression automatique dans $countdownSeconds s…",
                            style = MaterialTheme.typography.headlineSmall,
                            color = DadColors.PrintGreen,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Text(
                            text = "${doc.displayName}\n${selectedColor.labelFr} • ${doc.pageCount} page(s) • ${currentPrefs.savedPrinter.displayName}",
                            style = MaterialTheme.typography.bodyLarge,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth()
                        )
                        LinearProgressIndicator(
                            progress = { (3 - countdownSeconds) / 3f },
                            modifier = Modifier.fillMaxWidth()
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            OutlinedButton(
                                onClick = { countdownCancelled = true },
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 58.dp),
                                shape = RoundedCornerShape(16.dp)
                            ) {
                                Text("Annuler / Modifier")
                            }
                            Button(
                                onClick = { startPrintNow(currentPrefs, doc) },
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 58.dp),
                                shape = RoundedCornerShape(16.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = DadColors.PrintGreen)
                            ) {
                                Text("Imprimer !")
                            }
                        }
                    }

                    preparedDoc != null -> {
                        // Confirmation Mode (Default): Preview + Color toggle + Copies + Giant IMPRIMER button
                        val doc = preparedDoc!!
                        val printer = currentPrefs.savedPrinter

                        // Thumbnail + document summary
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (doc.previewBitmap != null) {
                                Image(
                                    bitmap = doc.previewBitmap.asImageBitmap(),
                                    contentDescription = "Aperçu page 1",
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier
                                        .size(width = 76.dp, height = 104.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(Color(0xFFF1F5F9))
                                )
                                Spacer(Modifier.width(14.dp))
                            }
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    text = doc.displayName,
                                    style = MaterialTheme.typography.titleMedium,
                                    maxLines = 2
                                )
                                Text(
                                    text = "${doc.detectedType.displayNameFr} • ${doc.pageCount} page${if (doc.pageCount > 1) "s" else ""}",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    text = "Imprimante : ${printer.displayName} (A4)",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                        }

                        // Color mode toggle buttons (pre-selected from tapped contact!)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            ColorModeChoiceCard(
                                label = "Noir & Blanc",
                                selected = selectedColor == ColorMode.MONOCHROME,
                                accentColor = DadColors.BwDark,
                                modifier = Modifier.weight(1f),
                                onClick = { selectedColor = ColorMode.MONOCHROME }
                            )
                            if (printer.colorSupported) {
                                ColorModeChoiceCard(
                                    label = "Couleur",
                                    selected = selectedColor == ColorMode.COLOR,
                                    accentColor = DadColors.PrimaryBlue,
                                    modifier = Modifier.weight(1f),
                                    onClick = { selectedColor = ColorMode.COLOR }
                                )
                            }
                        }

                        // Copies stepper
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("Nombre de copies", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                FilledTonalIconButton(
                                    onClick = { if (copies > 1) copies-- },
                                    enabled = copies > 1
                                ) {
                                    Icon(DadIcons.Remove, contentDescription = "Moins")
                                }
                                Text(
                                    text = "$copies",
                                    style = MaterialTheme.typography.titleLarge,
                                    modifier = Modifier.padding(horizontal = 18.dp)
                                )
                                FilledTonalIconButton(
                                    onClick = { if (copies < 20) copies++ }
                                ) {
                                    Icon(Icons.Default.Add, contentDescription = "Plus")
                                }
                            }
                        }

                        // Duplex switch when printer supports it & multi-page document
                        if (printer.duplexSupported && doc.pageCount > 1) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = "Imprimer recto-verso",
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Switch(
                                    checked = duplexEnabled,
                                    onCheckedChange = { duplexEnabled = it }
                                )
                            }
                        }

                        // Giant unmistakable green IMPRIMER button
                        Button(
                            onClick = { startPrintNow(currentPrefs, doc) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 64.dp),
                            shape = RoundedCornerShape(18.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = DadColors.PrintGreen)
                        ) {
                            Icon(DadIcons.Print, contentDescription = null, modifier = Modifier.size(28.dp))
                            Spacer(Modifier.width(10.dp))
                            Text(
                                text = "IMPRIMER (${selectedColor.labelFr.uppercase()})",
                                style = MaterialTheme.typography.labelLarge
                            )
                        }

                        OutlinedButton(
                            onClick = {
                                doc.cleanupTempFiles()
                                onClose()
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp),
                            shape = RoundedCornerShape(14.dp)
                        ) {
                            Text("Annuler")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ColorModeChoiceCard(
    label: String,
    selected: Boolean,
    accentColor: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Card(
        onClick = onClick,
        modifier = modifier.heightIn(min = 56.dp),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (selected) accentColor else MaterialTheme.colorScheme.surfaceVariant
        ),
        border = if (selected) BorderStroke(2.dp, accentColor) else null
    ) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(
                text = if (selected) "✓ $label" else label,
                style = MaterialTheme.typography.labelLarge,
                color = if (selected) Color.White else MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun PrintProgressCard(
    progress: PrintProgress,
    printerName: String,
    onClose: () -> Unit,
    onRetry: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        when (progress) {
            PrintProgress.Connecting -> {
                CircularProgressIndicator(modifier = Modifier.size(44.dp))
                Text("Connexion à $printerName…", style = MaterialTheme.typography.titleMedium)
            }
            PrintProgress.SearchingPrinter -> {
                CircularProgressIndicator(modifier = Modifier.size(44.dp))
                Text(
                    "Recherche de « $printerName » sur le Wi-Fi…",
                    style = MaterialTheme.typography.titleMedium,
                    textAlign = TextAlign.Center
                )
                Text(
                    "Elle a peut-être changé d'adresse. Patientez quelques secondes.",
                    style = MaterialTheme.typography.bodyMedium,
                    textAlign = TextAlign.Center
                )
            }
            PrintProgress.WaitingForPrinter -> {
                CircularProgressIndicator(modifier = Modifier.size(44.dp))
                Text(
                    "$printerName termine un autre document…",
                    style = MaterialTheme.typography.titleMedium,
                    textAlign = TextAlign.Center
                )
                Text(
                    "Votre document partira dès qu'elle sera libre.",
                    style = MaterialTheme.typography.bodyMedium,
                    textAlign = TextAlign.Center
                )
            }
            PrintProgress.UnblockingPrinter -> {
                CircularProgressIndicator(modifier = Modifier.size(44.dp))
                Text(
                    "Déblocage de $printerName…",
                    style = MaterialTheme.typography.titleMedium,
                    textAlign = TextAlign.Center
                )
                Text(
                    "Un ancien document resté coincé est retiré de l'imprimante.",
                    style = MaterialTheme.typography.bodyMedium,
                    textAlign = TextAlign.Center
                )
            }
            is PrintProgress.PreparingPages -> {
                CircularProgressIndicator(modifier = Modifier.size(44.dp))
                Text(
                    "Préparation page ${progress.currentPage} sur ${progress.totalPages}…",
                    style = MaterialTheme.typography.titleMedium
                )
                val ratio = if (progress.totalPages > 0) progress.currentPage.toFloat() / progress.totalPages else 0f
                LinearProgressIndicator(progress = { ratio }, modifier = Modifier.fillMaxWidth())
            }
            PrintProgress.SendingToPrinter -> {
                CircularProgressIndicator(modifier = Modifier.size(44.dp))
                Text("Envoi vers $printerName…", style = MaterialTheme.typography.titleMedium)
            }
            is PrintProgress.Success -> {
                Icon(
                    Icons.Default.CheckCircle,
                    contentDescription = null,
                    tint = DadColors.PrintGreen,
                    modifier = Modifier.size(56.dp)
                )
                Text(
                    "C'est parti !",
                    style = MaterialTheme.typography.headlineSmall,
                    color = DadColors.PrintGreen
                )
                Text(
                    progress.messageFr,
                    style = MaterialTheme.typography.bodyLarge,
                    textAlign = TextAlign.Center
                )
                Button(
                    onClick = onClose,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 56.dp),
                    shape = RoundedCornerShape(16.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = DadColors.PrintGreen)
                ) {
                    Text("Fermer")
                }
            }
            is PrintProgress.Failure -> {
                Icon(
                    DadIcons.Error,
                    contentDescription = null,
                    tint = DadColors.ErrorRed,
                    modifier = Modifier.size(56.dp)
                )
                Text(
                    progress.headlineFr,
                    style = MaterialTheme.typography.titleLarge,
                    color = DadColors.ErrorRed,
                    textAlign = TextAlign.Center
                )
                Text(
                    progress.detailFr,
                    style = MaterialTheme.typography.bodyLarge,
                    textAlign = TextAlign.Center
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        onClick = onClose,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 52.dp)
                    ) { Text("Fermer") }
                    Button(
                        onClick = onRetry,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 52.dp)
                    ) { Text("Réessayer") }
                }
            }
        }
    }
}
