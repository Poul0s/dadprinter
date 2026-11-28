package com.dadprinter.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.dadprinter.app.DadPrinterApplication
import com.dadprinter.app.R
import com.dadprinter.app.data.SavedPrinter
import com.dadprinter.app.pipeline.PrintProgress
import com.dadprinter.app.render.PreparedPrintDocument
import com.dadprinter.app.ui.MainActivity
import com.dadprinter.core.model.PrintOptions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

data class ActivePrintJobUiState(
    val jobToken: String,
    val documentName: String,
    val progress: PrintProgress
)

/**
 * Resilient Foreground Service (`shortService` on Android 14+) that executes print jobs safely
 * even on aggressive OEM battery managers (Xiaomi Redmi MIUI / HyperOS, ColorOS) and even if
 * the user leaves the share sheet immediately after tapping "Imprimer".
 */
class PrintJobForegroundService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var currentJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureChannels()

        if (intent?.action == ACTION_CANCEL) {
            cancelCurrentJob(
                title = "Impression annulée",
                body = "Le document n'a pas été (entièrement) envoyé à l'imprimante."
            )
            stopSelf(startId)
            return START_NOT_STICKY
        }

        val token = intent?.getStringExtra(EXTRA_JOB_TOKEN)
        val payload = token?.let { pendingPayloads.remove(it) }
        if (payload == null) {
            stopSelf(startId)
            return START_NOT_STICKY
        }

        val initialNotification = buildProgressNotification(
            title = "Impression : ${payload.prepared.displayName}",
            text = "Connexion à ${payload.printer.displayName}…",
            indeterminate = true,
            progress = 0,
            max = 100
        )

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID_PROGRESS,
                initialNotification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE
            )
        } else {
            startForeground(NOTIFICATION_ID_PROGRESS, initialNotification)
        }

        val app = application as DadPrinterApplication
        _activeState.value = ActivePrintJobUiState(
            jobToken = token,
            documentName = payload.prepared.displayName,
            progress = PrintProgress.Connecting
        )

        currentJob = serviceScope.launch {
            var succeeded = false
            try {
                val finalState = app.container.orchestrator.printPreparedDocument(
                    printer = payload.printer,
                    prepared = payload.prepared,
                    options = payload.options
                ) { progress ->
                    if (!isActive) return@printPreparedDocument
                    _activeState.value = ActivePrintJobUiState(
                        jobToken = token,
                        documentName = payload.prepared.displayName,
                        progress = progress
                    )
                    updateNotification(payload.prepared.displayName, payload.printer.displayName, progress)
                }

                succeeded = finalState is PrintProgress.Success
                if (succeeded) {
                    app.container.directShareManager.reportUsed(payload.options.colorMode)
                }
                postCompletionNotification(payload.prepared.displayName, finalState)
            } finally {
                if (succeeded || payload.cleanupOnFailure) {
                    payload.prepared.cleanupTempFiles()
                }
                stopForeground(STOP_FOREGROUND_REMOVE)
                // A progress update racing with "Annuler" must never leave an ongoing ghost notification
                (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
                    .cancel(NOTIFICATION_ID_PROGRESS)
                stopSelf(startId)
            }
        }

        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int) {
        // Android 14+ shortService safety timeout (~3 min): stop cleanly instead of triggering a system ANR
        cancelCurrentJob(
            title = "Impression interrompue",
            body = "Le document était trop long à envoyer. Essayez d'imprimer moins de pages à la fois."
        )
        stopSelf(startId)
    }

    private fun cancelCurrentJob(title: String, body: String) {
        val wasRunning = currentJob?.isActive == true
        currentJob?.cancel()
        _activeState.value = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.cancel(NOTIFICATION_ID_PROGRESS)
        if (wasRunning) {
            postResultNotification(title, body)
        }
    }

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun updateNotification(docName: String, printerName: String, progress: PrintProgress) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val notif = when (progress) {
            PrintProgress.Connecting -> buildProgressNotification(
                "Impression : $docName",
                "Connexion à $printerName…",
                indeterminate = true, 0, 100
            )
            PrintProgress.SearchingPrinter -> buildProgressNotification(
                "Impression : $docName",
                "Recherche de $printerName sur le Wi-Fi…",
                indeterminate = true, 0, 100
            )
            PrintProgress.WaitingForPrinter -> buildProgressNotification(
                "Impression : $docName",
                "$printerName termine un autre document…",
                indeterminate = true, 0, 100
            )
            PrintProgress.UnblockingPrinter -> buildProgressNotification(
                "Impression : $docName",
                "Déblocage de $printerName…",
                indeterminate = true, 0, 100
            )
            is PrintProgress.PreparingPages -> buildProgressNotification(
                "Préparation : $docName",
                "Page ${progress.currentPage} sur ${progress.totalPages}…",
                indeterminate = false, progress.currentPage, progress.totalPages.coerceAtLeast(1)
            )
            PrintProgress.SendingToPrinter -> buildProgressNotification(
                "Envoi vers $printerName",
                "Transmission du document…",
                indeterminate = true, 0, 100
            )
            else -> return
        }
        nm.notify(NOTIFICATION_ID_PROGRESS, notif)
    }

    private fun postCompletionNotification(docName: String, finalState: PrintProgress) {
        val (title, body) = when (finalState) {
            is PrintProgress.Success -> "Impression lancée ✅" to "$docName — ${finalState.messageFr}"
            is PrintProgress.Failure -> finalState.headlineFr to finalState.detailFr
            else -> return
        }
        postResultNotification(title, body)
    }

    private fun postResultNotification(title: String, body: String) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val notif = NotificationCompat.Builder(this, CHANNEL_RESULT)
            .setSmallIcon(R.drawable.ic_printer_notif)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setAutoCancel(true)
            .setContentIntent(openIntent)
            .build()
        nm.notify(NOTIFICATION_ID_RESULT, notif)
    }

    private fun buildProgressNotification(
        title: String,
        text: String,
        indeterminate: Boolean,
        progress: Int,
        max: Int
    ): Notification {
        val cancelIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, PrintJobForegroundService::class.java).setAction(ACTION_CANCEL),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_PROGRESS)
            .setSmallIcon(R.drawable.ic_printer_notif)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(max, progress, indeterminate)
            .addAction(0, "Annuler", cancelIntent)
            .build()
    }

    private fun ensureChannels() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val progressCh = NotificationChannel(
            CHANNEL_PROGRESS,
            "Impression en cours",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Affiche la progression pendant l'envoi d'un document à l'imprimante."
        }
        val resultCh = NotificationChannel(
            CHANNEL_RESULT,
            "Résultat d'impression",
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = "Confirme que le document a bien été envoyé ou signale un souci."
        }
        nm.createNotificationChannel(progressCh)
        nm.createNotificationChannel(resultCh)
    }

    companion object {
        private const val CHANNEL_PROGRESS = "dadprinter_progress"
        private const val CHANNEL_RESULT = "dadprinter_result"
        private const val NOTIFICATION_ID_PROGRESS = 2001
        private const val NOTIFICATION_ID_RESULT = 2002
        private const val EXTRA_JOB_TOKEN = "extra_job_token"
        private const val ACTION_CANCEL = "com.dadprinter.app.ACTION_CANCEL_PRINT"

        private data class PendingPrintPayload(
            val printer: SavedPrinter,
            val prepared: PreparedPrintDocument,
            val options: PrintOptions,
            val cleanupOnFailure: Boolean
        )

        private val pendingPayloads = ConcurrentHashMap<String, PendingPrintPayload>()
        private val _activeState = MutableStateFlow<ActivePrintJobUiState?>(null)
        val activeState: StateFlow<ActivePrintJobUiState?> = _activeState.asStateFlow()

        fun clearActiveState() {
            _activeState.value = null
        }

        fun enqueuePrint(
            context: Context,
            printer: SavedPrinter,
            prepared: PreparedPrintDocument,
            options: PrintOptions,
            cleanupOnFailure: Boolean = false
        ): String {
            val token = prepared.id
            pendingPayloads[token] = PendingPrintPayload(printer, prepared, options, cleanupOnFailure)
            val intent = Intent(context, PrintJobForegroundService::class.java).apply {
                putExtra(EXTRA_JOB_TOKEN, token)
            }
            context.startForegroundService(intent)
            return token
        }
    }
}
