package com.dadprinter.app.ui.settings

import android.widget.Toast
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Share
import com.dadprinter.app.ui.theme.DadIcons
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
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
import com.dadprinter.app.BuildConfig
import com.dadprinter.app.data.AppPreferences
import com.dadprinter.app.data.SavedPrinter
import com.dadprinter.app.ui.theme.DadColors
import com.dadprinter.app.util.OemCompatHelper
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    container: AppContainer,
    prefs: AppPreferences,
    onBack: () -> Unit,
    onChangePrinter: () -> Unit,
    onPrintTestPage: (SavedPrinter) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var showRenameDialog by remember { mutableStateOf(false) }
    var renameText by remember(prefs.savedPrinter?.displayName) {
        mutableStateOf(prefs.savedPrinter?.displayName.orEmpty())
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Paramètres", fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Retour")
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
            // 1. Share behavior toggle (Confirmation vs Instant 1-Click)
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text("Partage rapide (contacts N&B / Couleur)", style = MaterialTheme.typography.titleMedium)

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Impression immédiate (1 clic)",
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = FontWeight.SemiBold
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = if (prefs.instantSharePrint) {
                                    "ACTIVÉ : lance l'impression tout de suite dès le clic sur le contact (avec 3 secondes pour annuler)."
                                } else {
                                    "DÉSACTIVÉ : affiche d'abord l'aperçu, le nombre de copies et un gros bouton vert IMPRIMER."
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        Switch(
                            checked = prefs.instantSharePrint,
                            onCheckedChange = { enabled ->
                                scope.launch { container.preferencesRepository.setInstantSharePrint(enabled) }
                            }
                        )
                    }

                    if (prefs.savedPrinter?.duplexSupported == true) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Recto-verso par défaut",
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = "Économise du papier sur les documents de plusieurs pages.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Spacer(Modifier.width(12.dp))
                            Switch(
                                checked = prefs.defaultDuplexEnabled,
                                onCheckedChange = { enabled ->
                                    scope.launch { container.preferencesRepository.setDefaultDuplexEnabled(enabled) }
                                }
                            )
                        }
                    }
                }
            }

            // 2. Configured Printer Management
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text("Mon imprimante", style = MaterialTheme.typography.titleMedium)
                    val printer = prefs.savedPrinter
                    if (printer != null) {
                        Text(printer.displayName, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Bold)
                        Text(
                            "${printer.makeAndModel} • ${printer.uri}",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                onClick = { showRenameDialog = true },
                                modifier = Modifier.weight(1f)
                            ) { Text("Renommer") }
                            OutlinedButton(
                                onClick = onChangePrinter,
                                modifier = Modifier.weight(1f)
                            ) { Text("Changer") }
                        }
                        Button(
                            onClick = { onPrintTestPage(printer) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 50.dp),
                            shape = RoundedCornerShape(14.dp)
                        ) {
                            Icon(DadIcons.Print, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text("Imprimer une page de test")
                        }
                    } else {
                        Button(
                            onClick = onChangePrinter,
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("Configurer une imprimante") }
                    }
                }
            }

            // 3. System Integrations ("Accès partout")
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text("Boutons d'accès Android", style = MaterialTheme.typography.titleMedium)
                    OutlinedButton(
                        onClick = { OemCompatHelper.openAndroidPrintSettings(context) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 52.dp),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Icon(DadIcons.Print, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("Activer dans le menu Imprimer d'Android")
                    }
                    OutlinedButton(
                        onClick = {
                            container.directShareManager.publishShareContacts(prefs.savedPrinter)
                            Toast.makeText(
                                context,
                                "Contacts « Imprimer N&B » et « Imprimer Couleur » actualisés !",
                                Toast.LENGTH_SHORT
                            ).show()
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 52.dp),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Icon(Icons.Default.Share, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("Actualiser les 2 contacts de partage")
                    }
                }
            }

            // 4. Redmi / Xiaomi MIUI / HyperOS Helper Card
            val isXiaomi = remember { OemCompatHelper.isXiaomiOrMiui() }
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(
                    containerColor = if (isXiaomi) DadColors.WarningAmberSoft else MaterialTheme.colorScheme.surfaceVariant
                ),
                border = if (isXiaomi) BorderStroke(1.5.dp, DadColors.WarningAmber) else null
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = if (isXiaomi) {
                            "Aide téléphone Xiaomi / Redmi (MIUI / HyperOS)"
                        } else {
                            "Compatibilité MIUI / Xiaomi / Batterie"
                        },
                        style = MaterialTheme.typography.titleMedium
                    )
                    Text(
                        text = "• Dans le menu Partager de Redmi/MIUI, les 2 boutons « Imprimer N&B » et « Imprimer Couleur » sont toujours visibles dans la liste des applications.\n" +
                            "• Si un gros document s'interrompt écran éteint, choisissez « Pas de restriction » dans les réglages batterie ci-dessous.",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    OutlinedButton(
                        onClick = { OemCompatHelper.openBatteryOptimizationSettings(context) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 50.dp),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Icon(DadIcons.BatteryAlert, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("Réglages batterie de DadPrinter")
                    }
                }
            }

            // 5. Supported Document Formats
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text("Documents pris en charge", style = MaterialTheme.typography.titleMedium)
                    Text(
                        text = "• PDF (.pdf)\n" +
                            "• Photos & Images (JPEG, PNG, WebP, HEIC, GIF, BMP)\n" +
                            "• Word (.docx) et LibreOffice (.odt)\n" +
                            "• Tableurs Excel (.xlsx) et CSV (.csv)\n" +
                            "• Pages Web (.html), RTF (.rtf), Texte (.txt) et Markdown (.md)\n" +
                            "• Format A4 automatique • 100 % local, sans pub\n" +
                            "• Version : DadPrinter v${BuildConfig.VERSION_NAME}",
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }
        }
    }

    if (showRenameDialog) {
        AlertDialog(
            onDismissRequest = { showRenameDialog = false },
            title = { Text("Renommer l'imprimante") },
            text = {
                OutlinedTextField(
                    value = renameText,
                    onValueChange = { renameText = it },
                    label = { Text("Ex : Imprimante du salon") },
                    singleLine = true
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        scope.launch {
                            container.preferencesRepository.renamePrinter(renameText)
                            val updated = container.preferencesRepository.getCurrentPreferences().savedPrinter
                            container.directShareManager.publishShareContacts(updated)
                            com.dadprinter.app.widget.DadPrinterWidgetReceiver.refreshAll(context)
                            showRenameDialog = false
                        }
                    }
                ) { Text("Enregistrer") }
            },
            dismissButton = {
                TextButton(onClick = { showRenameDialog = false }) { Text("Annuler") }
            }
        )
    }
}
