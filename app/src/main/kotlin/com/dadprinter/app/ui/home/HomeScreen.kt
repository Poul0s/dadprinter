package com.dadprinter.app.ui.home

import android.util.Log
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Warning
import com.dadprinter.app.ui.theme.DadIcons
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.dadprinter.app.AppContainer
import com.dadprinter.app.data.AppPreferences
import com.dadprinter.app.data.PrintHistoryEntry
import com.dadprinter.app.data.SavedPrinter
import com.dadprinter.app.pipeline.PrintProgress
import com.dadprinter.app.service.PrintJobForegroundService
import com.dadprinter.app.ui.theme.DadColors
import com.dadprinter.core.model.PrinterHealth
import com.dadprinter.core.model.PrinterJobInfo
import com.dadprinter.core.model.PrinterStatusReport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    container: AppContainer,
    prefs: AppPreferences,
    onPickDocument: () -> Unit,
    onPickPhoto: () -> Unit,
    onPrintTestPage: (SavedPrinter) -> Unit,
    onOpenSettings: () -> Unit,
    onOpenPrinterSetup: () -> Unit
) {
    val printer = prefs.savedPrinter
    val activeJob by PrintJobForegroundService.activeState.collectAsState()
    var statusRefreshTick by remember { mutableIntStateOf(0) }
    var statusReport by remember { mutableStateOf<PrinterStatusReport?>(null) }
    var checkingStatus by remember { mutableStateOf(false) }
    var searchingPrinter by remember { mutableStateOf(false) }
    var unblocking by remember { mutableStateOf(false) }
    var unblockFailed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(printer?.uri, statusRefreshTick) {
        if (printer == null) {
            statusReport = null
            return@LaunchedEffect
        }
        checkingStatus = true
        val report = withContext(Dispatchers.IO) {
            container.ippClient.getStatus(printer.uri)
        }
        if (report.health == PrinterHealth.OFFLINE) {
            // Maybe the box gave the printer a new IP address: look for it on the Wi-Fi.
            // When found, the saved address changes and this effect restarts with the new one.
            searchingPrinter = true
            val moved = try {
                container.printerRelocator.relocate(printer)
            } finally {
                searchingPrinter = false
            }
            if (moved != null && moved.uri != printer.uri) return@LaunchedEffect
        } else if (printer.uuid == null) {
            withContext(Dispatchers.IO) {
                runCatching { container.ippClient.getCapabilities(printer.uri).uuid }.getOrNull()
            }?.let { container.preferencesRepository.rememberPrinterUuid(printer.uri, it) }
        }
        if (report.stuckJobs.isEmpty()) unblockFailed = false
        statusReport = report
        checkingStatus = false
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("DadPrinter", fontWeight = FontWeight.Bold) },
                actions = {
                    IconButton(onClick = onOpenSettings) {
                        Icon(
                            Icons.Default.Settings,
                            contentDescription = "Paramètres",
                            tint = Color.White,
                            modifier = Modifier.size(28.dp)
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    titleContentColor = Color.White
                )
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            // 1. Live active print progress banner (if printing right now)
            activeJob?.let { job ->
                ActivePrintBanner(
                    docName = job.documentName,
                    progress = job.progress,
                    onDismiss = { PrintJobForegroundService.clearActiveState() }
                )
            }

            // 2. Printer Status Card
            if (printer != null) {
                PrinterStatusCard(
                    printer = printer,
                    report = statusReport,
                    checking = checkingStatus,
                    searching = searchingPrinter,
                    onRefresh = { statusRefreshTick++ },
                    unblocking = unblocking,
                    unblockFailed = unblockFailed,
                    onUnblock = { stuck ->
                        scope.launch {
                            unblocking = true
                            unblockFailed = false
                            val outcome = withContext(Dispatchers.IO) {
                                container.ippClient.cancelStuckJobs(printer.uri, stuck)
                            }
                            Log.w("DadPrinter", "Unblock ${if (outcome.freed) "succeeded" else "FAILED"}: ${outcome.steps}")
                            unblocking = false
                            unblockFailed = !outcome.freed
                            statusRefreshTick++
                        }
                    },
                    onTestPage = { onPrintTestPage(printer) },
                    onChangePrinter = onOpenPrinterSetup
                )
            } else {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(18.dp),
                    colors = CardDefaults.cardColors(containerColor = DadColors.WarningAmberSoft)
                ) {
                    Column(
                        modifier = Modifier.padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text(
                            text = "Aucune imprimante configurée",
                            style = MaterialTheme.typography.titleLarge,
                            color = DadColors.WarningAmber
                        )
                        Button(
                            onClick = onOpenPrinterSetup,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 56.dp),
                            shape = RoundedCornerShape(14.dp)
                        ) {
                            Text("Trouver mon imprimante")
                        }
                    }
                }
            }

            // 3. Two HUGE obvious action buttons
            Button(
                onClick = onPickDocument,
                enabled = printer != null,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 82.dp),
                shape = RoundedCornerShape(20.dp),
                colors = ButtonDefaults.buttonColors(containerColor = DadColors.PrimaryBlue)
            ) {
                Icon(DadIcons.Description, contentDescription = null, modifier = Modifier.size(34.dp))
                Spacer(Modifier.width(14.dp))
                Column(horizontalAlignment = Alignment.Start) {
                    Text("Imprimer un document", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "PDF, Word, Excel, PowerPoint, Texte…",
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color(0xFFDBEAFE)
                    )
                }
            }

            Button(
                onClick = onPickPhoto,
                enabled = printer != null,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 82.dp),
                shape = RoundedCornerShape(20.dp),
                colors = ButtonDefaults.buttonColors(containerColor = DadColors.PrintGreen)
            ) {
                Icon(DadIcons.Image, contentDescription = null, modifier = Modifier.size(34.dp))
                Spacer(Modifier.width(14.dp))
                Column(horizontalAlignment = Alignment.Start) {
                    Text("Imprimer une photo", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Depuis votre galerie (1 ou plusieurs photos)",
                        style = MaterialTheme.typography.bodyMedium,
                        color = DadColors.PrintGreenSoft
                    )
                }
            }

            // 4. Friendly Share Tip Card
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
            ) {
                Row(
                    modifier = Modifier.padding(16.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    Icon(
                        Icons.Default.Info,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(26.dp)
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = "Encore plus rapide : le bouton Partager",
                            style = MaterialTheme.typography.titleMedium
                        )
                        Text(
                            text = "Depuis WhatsApp, Gmail ou vos fichiers, appuyez sur Partager puis choisissez « Imprimer N&B » ou « Imprimer Couleur » comme un contact.",
                            style = MaterialTheme.typography.bodyMedium
                        )
                        Text(
                            text = if (prefs.instantSharePrint) {
                                "Mode actif : Impression immédiate (1 clic)"
                            } else {
                                "Mode actif : Aperçu avant d'imprimer (modifiable dans Paramètres)"
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }

            // 5. Recent Print History (last 5)
            if (prefs.recentHistory.isNotEmpty()) {
                Text(
                    text = "Dernières impressions",
                    style = MaterialTheme.typography.titleMedium
                )
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    prefs.recentHistory.take(5).forEach { entry ->
                        HistoryRowCard(entry)
                    }
                }
            }
        }
    }
}

@Composable
private fun PrinterStatusCard(
    printer: SavedPrinter,
    report: PrinterStatusReport?,
    checking: Boolean,
    searching: Boolean,
    onRefresh: () -> Unit,
    unblocking: Boolean,
    unblockFailed: Boolean,
    onUnblock: (List<PrinterJobInfo>) -> Unit,
    onTestPage: () -> Unit,
    onChangePrinter: () -> Unit
) {
    val (bgColor, borderColor, iconColor, icon) = when (report?.health) {
        PrinterHealth.READY, PrinterHealth.BUSY -> Quad(
            DadColors.PrintGreenSoft, DadColors.PrintGreen, DadColors.PrintGreen, Icons.Default.CheckCircle
        )
        PrinterHealth.WARNING -> Quad(
            DadColors.WarningAmberSoft, DadColors.WarningAmber, DadColors.WarningAmber, Icons.Default.Warning
        )
        PrinterHealth.ERROR, PrinterHealth.OFFLINE -> Quad(
            DadColors.ErrorRedSoft, DadColors.ErrorRed, DadColors.ErrorRed, DadIcons.Error
        )
        null -> Quad(
            MaterialTheme.colorScheme.surface, MaterialTheme.colorScheme.outlineVariant, MaterialTheme.colorScheme.primary, DadIcons.Print
        )
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = bgColor),
        border = BorderStroke(1.5.dp, borderColor)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (checking) {
                    CircularProgressIndicator(modifier = Modifier.size(28.dp), strokeWidth = 3.dp)
                } else {
                    Icon(icon, contentDescription = null, tint = iconColor, modifier = Modifier.size(30.dp))
                }
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = printer.displayName,
                        style = MaterialTheme.typography.titleLarge,
                        color = Color(0xFF0F172A)
                    )
                    Text(
                        text = when {
                            searching -> "Recherche de l'imprimante sur le Wi-Fi…"
                            checking -> "Vérification de l'imprimante…"
                            report != null -> report.headlineFr
                            else -> "Imprimante configurée"
                        },
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = iconColor
                    )
                }
                IconButton(onClick = onRefresh) {
                    Icon(Icons.Default.Refresh, contentDescription = "Actualiser", tint = Color(0xFF0F172A))
                }
            }

            if (!checking && report != null && report.health != PrinterHealth.READY) {
                Text(
                    text = report.detailFr,
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color(0xFF1E293B)
                )
            }

            if (unblockFailed && !unblocking) {
                Text(
                    text = "L'imprimante n'a pas libéré le document. Éteignez-la avec son bouton, attendez 10 secondes, " +
                        "rallumez-la, puis appuyez sur Actualiser.",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = DadColors.ErrorRed
                )
            }

            if (!checking && report != null && report.stuckJobs.isNotEmpty()) {
                Button(
                    onClick = { onUnblock(report.stuckJobs) },
                    enabled = !unblocking,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 56.dp),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = DadColors.ErrorRed)
                ) {
                    if (unblocking) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(22.dp),
                            strokeWidth = 2.5.dp,
                            color = Color.White
                        )
                        Spacer(Modifier.width(10.dp))
                        Text("Déblocage en cours…")
                    } else {
                        Text("Débloquer l'imprimante")
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    onClick = onTestPage,
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text("Page de test")
                }
                OutlinedButton(
                    onClick = onChangePrinter,
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text("Changer")
                }
            }
        }
    }
}

@Composable
private fun ActivePrintBanner(
    docName: String,
    progress: PrintProgress,
    onDismiss: () -> Unit
) {
    val isFinished = progress is PrintProgress.Success || progress is PrintProgress.Failure
    val bg = when (progress) {
        is PrintProgress.Success -> DadColors.PrintGreenSoft
        is PrintProgress.Failure -> DadColors.ErrorRedSoft
        else -> MaterialTheme.colorScheme.primaryContainer
    }
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = bg)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = when (progress) {
                    PrintProgress.Connecting -> "Connexion à l'imprimante…"
                    PrintProgress.SearchingPrinter -> "Recherche de l'imprimante sur le Wi-Fi…"
                    PrintProgress.WaitingForPrinter -> "L'imprimante termine un autre document…"
                    PrintProgress.UnblockingPrinter -> "Déblocage de l'imprimante…"
                    is PrintProgress.PreparingPages -> "Préparation page ${progress.currentPage}/${progress.totalPages}…"
                    PrintProgress.SendingToPrinter -> "Envoi de « $docName »…"
                    is PrintProgress.Success -> "Impression lancée ✅"
                    is PrintProgress.Failure -> progress.headlineFr
                },
                style = MaterialTheme.typography.titleMedium,
                color = Color(0xFF0F172A)
            )
            when (progress) {
                is PrintProgress.PreparingPages -> {
                    val ratio = if (progress.totalPages > 0) progress.currentPage.toFloat() / progress.totalPages else 0f
                    LinearProgressIndicator(progress = { ratio }, modifier = Modifier.fillMaxWidth())
                }
                PrintProgress.Connecting, PrintProgress.SearchingPrinter, PrintProgress.SendingToPrinter,
                PrintProgress.WaitingForPrinter, PrintProgress.UnblockingPrinter -> {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
                is PrintProgress.Success -> Text(progress.messageFr, color = Color(0xFF14532D))
                is PrintProgress.Failure -> Text(progress.detailFr, color = DadColors.ErrorRed)
            }
            if (isFinished) {
                OutlinedButton(onClick = onDismiss) { Text("Fermer") }
            }
        }
    }
}

@Composable
private fun HistoryRowCard(entry: PrintHistoryEntry) {
    val dateFmt = remember { SimpleDateFormat("dd/MM HH:mm", Locale.FRANCE) }
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = if (entry.success) Icons.Default.CheckCircle else DadIcons.Error,
                contentDescription = null,
                tint = if (entry.success) DadColors.PrintGreen else DadColors.ErrorRed,
                modifier = Modifier.size(24.dp)
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = entry.documentName,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1
                )
                Text(
                    text = "${dateFmt.format(Date(entry.timestampMs))} • ${entry.colorMode.labelFr} • ${entry.pageCount} p.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

private data class Quad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)
