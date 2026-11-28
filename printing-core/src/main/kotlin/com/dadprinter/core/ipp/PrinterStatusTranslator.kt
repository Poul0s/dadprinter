package com.dadprinter.core.ipp

import com.dadprinter.core.model.PrinterHealth
import com.dadprinter.core.model.PrinterJobInfo
import com.dadprinter.core.model.PrinterStatusReport
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Translates RFC 8011 IPP printer-state and printer-state-reasons into plain, friendly French.
 *
 * Important RFC 8011 detail verified on HP ENVY 5000 series:
 * Reasons ending with `-report` (such as `spool-area-full-report`) are purely informational
 * and MUST NOT be surfaced as errors or warnings to the user.
 */
object PrinterStatusTranslator {

    fun translate(
        rawState: String,
        rawReasons: List<String>,
        acceptingJobs: Boolean = true
    ): PrinterStatusReport {
        // Filter out non-problematic and purely informational `-report` reasons
        val meaningfulReasons = rawReasons
            .map { it.trim().lowercase() }
            .filter { it.isNotEmpty() && it != "none" && !it.endsWith("-report") }

        val inkLow = meaningfulReasons.any {
            it.contains("marker-supply-low") || it.contains("toner-low") || it.contains("ink-low")
        }

        // Check blocking errors first
        val errorReason = meaningfulReasons.firstOrNull { isBlockingReason(it) }
        val isProcessingOnly = rawState.equals("processing", ignoreCase = true) && errorReason == null
        if (errorReason != null || rawState.equals("stopped", ignoreCase = true) || (!acceptingJobs && !isProcessingOnly)) {
            val (headline, detail) = describeReasonFr(errorReason, rawState, acceptingJobs)
            return PrinterStatusReport(
                health = PrinterHealth.ERROR,
                headlineFr = headline,
                detailFr = detail,
                rawState = rawState,
                rawReasons = rawReasons,
                inkLowWarning = inkLow
            )
        }

        // Real-world HP ENVY quirk: when processing or reporting spool-area-full-report,
        // HP sets printer-is-accepting-jobs=false while still accepting Validate-Job / waiting on panel.
        if (!acceptingJobs && isProcessingOnly) {
            return PrinterStatusReport(
                health = PrinterHealth.BUSY,
                headlineFr = "Imprimante occupée",
                detailFr = "Une impression est en cours ou attend sur l'écran de l'imprimante. Vous pouvez réessayer dans un instant.",
                rawState = rawState,
                rawReasons = rawReasons,
                inkLowWarning = inkLow
            )
        }

        // Check non-blocking warnings
        val warningReason = meaningfulReasons.firstOrNull { it.endsWith("-warning") || inkLow }
        if (warningReason != null) {
            val (headline, detail) = describeWarningFr(warningReason, inkLow)
            return PrinterStatusReport(
                health = PrinterHealth.WARNING,
                headlineFr = headline,
                detailFr = detail,
                rawState = rawState,
                rawReasons = rawReasons,
                inkLowWarning = inkLow
            )
        }

        return when (rawState.lowercase()) {
            "processing" -> PrinterStatusReport(
                health = PrinterHealth.BUSY,
                headlineFr = "Impression en cours…",
                detailFr = "Votre imprimante est en train de travailler.",
                rawState = rawState,
                rawReasons = rawReasons,
                inkLowWarning = false
            )
            else -> PrinterStatusReport(
                health = PrinterHealth.READY,
                headlineFr = "Prête à imprimer",
                detailFr = "L'imprimante est allumée et connectée au Wi-Fi.",
                rawState = rawState,
                rawReasons = rawReasons,
                inkLowWarning = false
            )
        }
    }

    /** The printer says "busy" but is actually blocked by dead jobs that will never print. */
    fun stuckJobsReport(base: PrinterStatusReport, stuck: List<PrinterJobInfo>): PrinterStatusReport {
        val oldest = stuck.first()
        val name = oldest.name.trim().takeIf { it.isNotEmpty() }?.let { "« ${it.take(60)} »" } ?: "Un ancien document"
        val sent = oldest.createdAtEpochMs?.let {
            val local = Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault())
            " envoyé le ${local.format(DateTimeFormatter.ofPattern("dd/MM 'à' HH:mm"))}"
        }.orEmpty()
        val others = if (stuck.size > 1) " (et ${stuck.size - 1} autre${if (stuck.size > 2) "s" else ""})" else ""
        return base.copy(
            health = PrinterHealth.ERROR,
            headlineFr = "Imprimante bloquée",
            detailFr = "$name$sent$others est resté coincé dans l'imprimante sans jamais s'imprimer. " +
                "Tant qu'il est là, elle refuse les nouveaux documents.",
            stuckJobs = stuck
        )
    }

    fun offlineReport(errorHint: String? = null): PrinterStatusReport = PrinterStatusReport(
        health = PrinterHealth.OFFLINE,
        headlineFr = "Imprimante introuvable",
        detailFr = "Vérifiez que l'imprimante est allumée et que votre téléphone est bien connecté au Wi-Fi de la maison.",
        rawState = "offline",
        rawReasons = listOfNotNull(errorHint),
        inkLowWarning = false
    )

    private fun isBlockingReason(reason: String): Boolean {
        if (reason.endsWith("-error")) return true
        val base = reason.removeSuffix("-warning").removeSuffix("-error")
        return base in setOf(
            "media-empty", "media-needed", "media-jam",
            "cover-open", "door-open", "interlock-open",
            "marker-supply-empty", "toner-empty", "opc-life-over",
            "output-area-full", "paused", "shutdown", "offline",
            "stopped-partly", "spool-area-full", "input-tray-missing",
            "marker-waste-full"
        )
    }

    private fun describeReasonFr(reason: String?, rawState: String, acceptingJobs: Boolean): Pair<String, String> {
        val base = reason?.removeSuffix("-error")?.removeSuffix("-warning").orEmpty()
        return when {
            base.contains("media-empty") || base.contains("media-needed") ->
                "Plus de papier" to "Ajoutez des feuilles A4 dans le bac de l'imprimante puis réessayez."
            base.contains("media-jam") ->
                "Bourrage papier" to "Une feuille est coincée dans l'imprimante. Retirez-la délicatement."
            base.contains("cover-open") || base.contains("door-open") || base.contains("interlock-open") ->
                "Capot ouvert" to "Refermez bien le capot ou la trappe de l'imprimante."
            base.contains("marker-supply-empty") || base.contains("toner-empty") ->
                "Cartouche d'encre vide" to "Remplacez la cartouche d'encre vide pour continuer."
            base.contains("input-tray-missing") ->
                "Bac à papier retiré" to "Remettez le bac à papier en place dans l'imprimante."
            base.contains("output-area-full") ->
                "Bac de sortie plein" to "Retirez les feuilles déjà imprimées."
            base.contains("paused") ->
                "Imprimante en pause" to "Appuyez sur le bouton Reprendre sur l'imprimante."
            !acceptingJobs ->
                "Imprimante indisponible" to "L'imprimante n'accepte pas de nouveaux documents pour le moment."
            else ->
                "Problème sur l'imprimante" to "Vérifiez l'écran ou les voyants de l'imprimante ($rawState)."
        }
    }

    private fun describeWarningFr(reason: String, inkLow: Boolean): Pair<String, String> {
        return when {
            inkLow -> "Prête (encre faible)" to "Vous pouvez imprimer, mais pensez à prévoir une cartouche de rechange."
            reason.contains("media-low") -> "Prête (peu de papier)" to "Il reste peu de feuilles dans le bac."
            else -> "Prête (alerte mineure)" to "L'imprimante fonctionne mais signale une petite alerte."
        }
    }
}
