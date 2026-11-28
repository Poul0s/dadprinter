package com.dadprinter.app.shortcuts

import android.content.Context
import android.content.Intent
import androidx.core.app.Person
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.dadprinter.app.R
import com.dadprinter.app.data.SavedPrinter
import com.dadprinter.app.ui.MainActivity
import com.dadprinter.app.ui.share.SharePrintActivity
import com.dadprinter.core.model.ColorMode

/**
 * Publishes two Direct Share "contacts" in Android's Sharesheet (Android 10+ Sharing Shortcuts API):
 * - "Imprimer — Noir & Blanc"
 * - "Imprimer — Couleur"
 *
 * Also reports usage on every print so Android's share-sheet ranker keeps them near the top.
 * Paired with two <activity-alias> entries in AndroidManifest.xml as a guaranteed fallback
 * for Xiaomi Redmi (MIUI/HyperOS) and older Android share sheets.
 */
class DirectShareManager(private val context: Context) {

    fun publishShareContacts(@Suppress("UNUSED_PARAMETER") printer: SavedPrinter?) {
        // The share sheet shows the long label under the icon on ~2 short lines: keep it short,
        // otherwise "Imprimer — Noir & Blan…" / "Imprimer — Couleur (H…" get truncated.
        val bwShortcut = buildContactShortcut(
            id = SHORTCUT_ID_BW,
            shortLabel = "Imprimer N&B",
            longLabel = "Imprimer Noir & Blanc",
            colorMode = ColorMode.MONOCHROME,
            iconRes = R.drawable.ic_share_bw,
            rank = 0
        )

        val colorShortcut = buildContactShortcut(
            id = SHORTCUT_ID_COLOR,
            shortLabel = "Imprimer Couleur",
            longLabel = "Imprimer Couleur",
            colorMode = ColorMode.COLOR,
            iconRes = R.drawable.ic_share_color,
            rank = 1
        )

        runCatching {
            ShortcutManagerCompat.pushDynamicShortcut(context, bwShortcut)
            ShortcutManagerCompat.pushDynamicShortcut(context, colorShortcut)
        }
    }

    fun reportUsed(colorMode: ColorMode) {
        val id = if (colorMode == ColorMode.COLOR) SHORTCUT_ID_COLOR else SHORTCUT_ID_BW
        runCatching {
            ShortcutManagerCompat.reportShortcutUsed(context, id)
        }
    }

    private fun buildContactShortcut(
        id: String,
        shortLabel: String,
        longLabel: String,
        colorMode: ColorMode,
        iconRes: Int,
        rank: Int
    ): ShortcutInfoCompat {
        val person = Person.Builder()
            .setName(shortLabel)
            .setKey(id)
            .setIcon(IconCompat.createWithResource(context, iconRes))
            .build()

        // When tapped from Share Sheet (Direct Share), Android routes to <share-target> SharePrintActivity
        // with EXTRA_SHORTCUT_ID. When tapped from app-icon long-press, this intent opens the picker directly!
        val intent = Intent(context, MainActivity::class.java).apply {
            action = MainActivity.ACTION_PICK_DOCUMENT
            putExtra(SharePrintActivity.EXTRA_COLOR_MODE, colorMode.name)
        }

        return ShortcutInfoCompat.Builder(context, id)
            .setShortLabel(shortLabel)
            .setLongLabel(longLabel)
            .setIcon(IconCompat.createWithResource(context, iconRes))
            .setPerson(person)
            .setLongLived(true)
            .setRank(rank)
            .setCategories(setOf(if (colorMode == ColorMode.COLOR) SHARE_CATEGORY_COLOR else SHARE_CATEGORY_BW))
            .setIntent(intent)
            .build()
    }

    companion object {
        const val SHORTCUT_ID_BW = "dadprinter_contact_bw"
        const val SHORTCUT_ID_COLOR = "dadprinter_contact_color"
        // Must match the <share-target> categories in res/xml/shortcuts.xml
        const val SHARE_CATEGORY_BW = "com.dadprinter.app.category.SHARE_TARGET_BW"
        const val SHARE_CATEGORY_COLOR = "com.dadprinter.app.category.SHARE_TARGET_COLOR"
    }
}
