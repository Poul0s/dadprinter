package com.dadprinter.app.widget

import android.content.Context
import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.updateAll
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import com.dadprinter.app.DadPrinterApplication
import com.dadprinter.app.ui.MainActivity
import kotlinx.coroutines.flow.first

/**
 * Simple, high-contrast Home Screen Widget ("Imprimer un document" / "Imprimer une photo").
 * Works reliably on Xiaomi Redmi / MIUI / HyperOS where pinned shortcuts are often blocked.
 */
class DadPrinterWidget : GlanceAppWidget() {

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val app = context.applicationContext as DadPrinterApplication
        val savedPrinter = runCatching {
            app.container.preferencesRepository.preferencesFlow.first().savedPrinter
        }.getOrNull()

        provideContent {
            GlanceTheme {
                WidgetContent(
                    context = context,
                    printerName = savedPrinter?.displayName ?: "Configurer une imprimante"
                )
            }
        }
    }

    @Composable
    private fun WidgetContent(context: Context, printerName: String) {
        val docIntent = Intent(context, MainActivity::class.java).apply {
            action = MainActivity.ACTION_PICK_DOCUMENT
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        val photoIntent = Intent(context, MainActivity::class.java).apply {
            action = MainActivity.ACTION_PICK_PHOTO
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }

        Column(
            modifier = GlanceModifier
                .fillMaxSize()
                .background(ColorProvider(Color(0xFFFFFFFF)))
                .cornerRadius(20.dp)
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "🖨️ DadPrinter",
                style = TextStyle(
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    color = ColorProvider(Color(0xFF0F172A))
                )
            )
            Text(
                text = printerName,
                style = TextStyle(
                    fontSize = 12.sp,
                    color = ColorProvider(Color(0xFF475569))
                ),
                maxLines = 1
            )
            Spacer(modifier = GlanceModifier.height(10.dp))
            Row(modifier = GlanceModifier.fillMaxWidth()) {
                Column(
                    modifier = GlanceModifier
                        .defaultWeight()
                        .background(ColorProvider(Color(0xFF1D4ED8)))
                        .cornerRadius(14.dp)
                        .clickable(actionStartActivity(docIntent))
                        .padding(vertical = 12.dp, horizontal = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = "📄 Document",
                        style = TextStyle(
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            color = ColorProvider(Color(0xFFFFFFFF))
                        )
                    )
                }
                Spacer(modifier = GlanceModifier.width(8.dp))
                Column(
                    modifier = GlanceModifier
                        .defaultWeight()
                        .background(ColorProvider(Color(0xFF15803D)))
                        .cornerRadius(14.dp)
                        .clickable(actionStartActivity(photoIntent))
                        .padding(vertical = 12.dp, horizontal = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = "🖼️ Photo",
                        style = TextStyle(
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            color = ColorProvider(Color(0xFFFFFFFF))
                        )
                    )
                }
            }
        }
    }
}

class DadPrinterWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = DadPrinterWidget()

    companion object {
        suspend fun refreshAll(context: Context) {
            runCatching { DadPrinterWidget().updateAll(context) }
        }
    }
}
