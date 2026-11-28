package com.dadprinter.app.ui.onboarding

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
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import com.dadprinter.app.ui.theme.DadIcons
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.dadprinter.app.AppContainer
import com.dadprinter.app.data.SavedPrinter
import com.dadprinter.app.ui.theme.DadColors
import com.dadprinter.app.util.OemCompatHelper
import com.dadprinter.core.model.DiscoveredPrinter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PrinterSetupScreen(
    container: AppContainer,
    canNavigateBack: Boolean,
    onBack: () -> Unit,
    onSetupFinished: () -> Unit,
    onPrintTestPage: (SavedPrinter) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var scanGeneration by remember { mutableIntStateOf(0) }
    var discoveredPrinters by remember { mutableStateOf<List<DiscoveredPrinter>>(emptyList()) }
    var isScanning by remember { mutableStateOf(true) }
    var configuredPrinter by remember { mutableStateOf<SavedPrinter?>(null) }
    var selectingPrinterId by remember { mutableStateOf<String?>(null) }
    var showManualIp by remember { mutableStateOf(false) }
    var manualIpInput by remember { mutableStateOf("") }
    var manualError by remember { mutableStateOf<String?>(null) }
    var probingManual by remember { mutableStateOf(false) }

    LaunchedEffect(scanGeneration) {
        isScanning = true
        discoveredPrinters = emptyList()
        // Discovery keeps listening, but the "searching" state must end so the user gets guidance
        launch {
            delay(25_000L)
            isScanning = false
            if (discoveredPrinters.isEmpty()) showManualIp = true
        }
        container.discovery.discoverPrinters(includeSubnetScan = true).collect { list ->
            discoveredPrinters = list
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = if (configuredPrinter != null) "Imprimante prête !" else "Choisir une imprimante",
                        fontWeight = FontWeight.Bold
                    )
                },
                navigationIcon = {
                    if (canNavigateBack) {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Retour")
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    titleContentColor = Color.White,
                    navigationIconContentColor = Color.White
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
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            val saved = configuredPrinter
            if (saved != null) {
                // Step 2: Friendly confirmation + Test Page + Android Print Service activation
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(18.dp),
                    colors = CardDefaults.cardColors(containerColor = DadColors.PrintGreenSoft),
                    border = BorderStroke(1.5.dp, DadColors.PrintGreen)
                ) {
                    Column(
                        modifier = Modifier.padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.Default.CheckCircle,
                                contentDescription = null,
                                tint = DadColors.PrintGreen,
                                modifier = Modifier.size(34.dp)
                            )
                            Spacer(Modifier.width(12.dp))
                            Column {
                                Text(
                                    text = saved.displayName,
                                    style = MaterialTheme.typography.titleLarge,
                                    color = Color(0xFF14532D)
                                )
                                Text(
                                    text = "Enregistrée ! Les 2 boutons Partager (Noir & Blanc et Couleur) sont prêts.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = Color(0xFF166534)
                                )
                            }
                        }
                    }
                }

                Button(
                    onClick = { onPrintTestPage(saved) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 60.dp),
                    shape = RoundedCornerShape(16.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = DadColors.PrintGreen)
                ) {
                    Icon(DadIcons.Print, contentDescription = null, modifier = Modifier.size(26.dp))
                    Spacer(Modifier.width(10.dp))
                    Text("Imprimer une page de test", style = MaterialTheme.typography.labelLarge)
                }

                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = "Astuce : activer dans le menu Imprimer d'Android",
                            style = MaterialTheme.typography.titleMedium
                        )
                        Text(
                            text = "Pour voir votre imprimante dans Chrome, Gmail ou la Galerie, appuyez ci-dessous puis activez l'interrupteur « DadPrinter ».",
                            style = MaterialTheme.typography.bodyMedium
                        )
                        OutlinedButton(
                            onClick = { OemCompatHelper.openAndroidPrintSettings(context) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 52.dp),
                            shape = RoundedCornerShape(14.dp)
                        ) {
                            Icon(Icons.Default.Settings, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text("Ouvrir les paramètres d'impression")
                        }
                    }
                }

                Button(
                    onClick = onSetupFinished,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 60.dp),
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Text("Terminer et ouvrir DadPrinter", style = MaterialTheme.typography.labelLarge)
                }
            } else {
                // Step 1: Discover LAN printers automatically
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
                ) {
                    Row(
                        modifier = Modifier.padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            DadIcons.Wifi,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.size(30.dp)
                        )
                        Spacer(Modifier.width(12.dp))
                        Text(
                            text = "Assurez-vous que votre imprimante est allumée et que le téléphone est sur le même Wi-Fi.",
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (isScanning) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                strokeWidth = 2.5.dp
                            )
                            Spacer(Modifier.width(10.dp))
                        }
                        Text(
                            text = if (discoveredPrinters.isEmpty()) {
                                if (isScanning) "Recherche sur le Wi-Fi…" else "Aucune imprimante trouvée"
                            } else {
                                "${discoveredPrinters.size} imprimante(s) trouvée(s)"
                            },
                            style = MaterialTheme.typography.titleMedium
                        )
                    }
                    OutlinedButton(onClick = { scanGeneration++ }) {
                        Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Relancer")
                    }
                }

                if (discoveredPrinters.isEmpty()) {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = if (isScanning) {
                                    "Recherche des imprimantes HP, Canon, Epson, Brother…"
                                } else {
                                    "Vérifiez que l'imprimante est allumée et connectée au même Wi-Fi que le téléphone, puis appuyez sur « Relancer »."
                                },
                                style = MaterialTheme.typography.bodyLarge
                            )
                            Text(
                                text = if (isScanning) {
                                    "Cela prend généralement 2 à 10 secondes."
                                } else {
                                    "Vous pouvez aussi l'ajouter avec son adresse IP ci-dessous."
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                } else {
                    discoveredPrinters.forEach { printer ->
                        DiscoveredPrinterCard(
                            printer = printer,
                            isSelecting = selectingPrinterId == printer.id,
                            enabled = selectingPrinterId == null,
                            onSelect = {
                                if (selectingPrinterId != null) return@DiscoveredPrinterCard
                                scope.launch {
                                    selectingPrinterId = printer.id
                                    try {
                                        // Enrich capabilities off the main thread so color, duplex & TLS TOFU are ready
                                        val enriched = withContext(Dispatchers.IO) {
                                            runCatching {
                                                val caps = container.ippClient.getCapabilities(printer.uri)
                                                printer.copy(
                                                    makeAndModel = caps.makeAndModel,
                                                    colorSupported = caps.colorSupported,
                                                    duplexSupported = caps.supportsDuplex,
                                                    uuid = caps.uuid ?: printer.uuid
                                                )
                                            }.getOrDefault(printer)
                                        }

                                        container.preferencesRepository.savePrinter(enriched)
                                        val savedNow = container.preferencesRepository.getCurrentPreferences().savedPrinter
                                        container.directShareManager.publishShareContacts(savedNow)
                                        com.dadprinter.app.widget.DadPrinterWidgetReceiver.refreshAll(context)
                                        configuredPrinter = savedNow
                                    } finally {
                                        selectingPrinterId = null
                                    }
                                }
                            }
                        )
                    }
                }

                Spacer(Modifier.height(6.dp))

                // Advanced fallback: Manual IP entry
                OutlinedButton(
                    onClick = { showManualIp = !showManualIp },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Text(
                        if (showManualIp) "Masquer l'ajout manuel" else "Imprimante introuvable ? Ajouter par adresse IP"
                    )
                }

                if (showManualIp) {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(
                                text = "Adresse IP de l'imprimante",
                                style = MaterialTheme.typography.titleMedium
                            )
                            Text(
                                text = "Exemple : 192.168.1.42 (visible sur l'écran de l'imprimante ou sur votre box internet).",
                                style = MaterialTheme.typography.bodyMedium
                            )
                            OutlinedTextField(
                                value = manualIpInput,
                                onValueChange = {
                                    manualIpInput = it
                                    manualError = null
                                },
                                label = { Text("Adresse IP ou lien ipp://") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            if (manualError != null) {
                                Text(
                                    text = manualError!!,
                                    color = MaterialTheme.colorScheme.error,
                                    style = MaterialTheme.typography.bodyMedium
                                )
                            }
                            Button(
                                onClick = {
                                    scope.launch {
                                        probingManual = true
                                        manualError = null
                                        val found = container.discovery.probeManualAddress(manualIpInput)
                                        probingManual = false
                                        if (found != null) {
                                            container.preferencesRepository.savePrinter(found)
                                            val savedNow = container.preferencesRepository.getCurrentPreferences().savedPrinter
                                            container.directShareManager.publishShareContacts(savedNow)
                                            com.dadprinter.app.widget.DadPrinterWidgetReceiver.refreshAll(context)
                                            configuredPrinter = savedNow
                                        } else {
                                            manualError = "Aucune imprimante compatible n'a répondu à cette adresse."
                                        }
                                    }
                                },
                                enabled = !probingManual && manualIpInput.isNotBlank(),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 52.dp),
                                shape = RoundedCornerShape(14.dp)
                            ) {
                                if (probingManual) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(20.dp),
                                        color = Color.White,
                                        strokeWidth = 2.dp
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text("Vérification…")
                                } else {
                                    Text("Connecter cette imprimante")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DiscoveredPrinterCard(
    printer: DiscoveredPrinter,
    isSelecting: Boolean,
    enabled: Boolean,
    onSelect: () -> Unit
) {
    Card(
        onClick = onSelect,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 3.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(18.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                DadIcons.Print,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(38.dp)
            )
            Spacer(Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = printer.displayName,
                    style = MaterialTheme.typography.titleMedium
                )
                val capsLabel = buildList {
                    add(if (printer.colorSupported) "Couleur & N&B" else "Noir & Blanc")
                    if (printer.duplexSupported) add("Recto-verso")
                }.joinToString(" • ")
                Text(
                    text = capsLabel,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = printer.host,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (isSelecting) {
                CircularProgressIndicator(
                    modifier = Modifier.size(22.dp),
                    strokeWidth = 2.5.dp
                )
            } else {
                Text(
                    text = "Choisir",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        }
    }
}
