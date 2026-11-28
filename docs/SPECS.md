# Spécifications — DadPrinter

**Nom de l'application** : DadPrinter
**Plateforme** : Android (API 26+ / Android 8.0 à Android 15/16)
**Objectif** : Rendre l'impression sur Android aussi simple qu'envoyer un message à un contact — **0 publicité, 0 achat intégré, 0 compte cloud, 100 % réseau local Wi-Fi**.

---

## 1. Utilisateurs cibles & Principes ergonomiques

DadPrinter est pensée pour des personnes peu à l'aise avec l'informatique (parents, seniors, utilisateurs occasionnels) :

1. **Aucune ambiguïté** : gros boutons (≥ 56–64 dp), fort contraste, textes en français courant sans jargon réseau (`IPP`, `mDNS`, `PWG` cachés dans le menu *Avancé*).
2. **Format A4 par défaut** (`iso_a4_210x297mm`) : évite les erreurs de format *US Letter* fréquentes sur les imprimantes HP vendues en France.
3. **Messages d'erreur traduits en actions concrètes** :
   - `media-empty` / `media-needed` → *« Plus de papier dans le bac »*
   - `cover-open` / `door-open` → *« Le capot de l'imprimante est ouvert »*
   - `media-jam` → *« Bourrage papier détecté »*
   - `marker-supply-empty` / `toner-empty` → *« Cartouche d'encre vide »*
   - `offline` / timeout → *« Imprimante éteinte ou déconnectée du Wi-Fi »* + bouton **Réessayer**
   - Les codes informatifs `-report` (ex. `spool-area-full-report` sur HP ENVY) sont ignorés pour ne pas générer de fausses alertes.
4. **Permissions minimales** : aucune demande de localisation GPS, aucun accès global au stockage (`Photo Picker` et `Storage Access Framework` uniquement).

---

## 2. Points d'accès (« Boutons partout »)

Une fois l'imprimante configurée, l'utilisateur peut imprimer depuis **7 points d'entrée** :

1. **Partage Direct façon « Contact » (Direct Share / Sharing Shortcuts)** :
   - 🖨️ **Imprimer — Noir & Blanc** (icône monochrome dédiée)
   - 🖨️ **Imprimer — Couleur** (icône couleur dédiée)
   - Publiés automatiquement via `ShortcutManagerCompat` + `shortcuts.xml` dès qu'une imprimante est configurée, avec `reportShortcutUsed()` pour les maintenir en haut de la feuille de partage.
2. **Partage Android standard — Double icône garantie (Secours MIUI / HyperOS)** :
   - Deux `<activity-alias>` distincts (**« Imprimer N&B »** et **« Imprimer Couleur »**) sur `ACTION_SEND` et `ACTION_SEND_MULTIPLE`.
   - Garantit la présence des 2 boutons même sur les surcouches qui masquent ou replient la rangée Direct Share (Xiaomi Redmi MIUI/HyperOS, certaines apps tierces).
3. **Service d'impression natif Android (`android.printservice.PrintService`)** :
   - L'imprimante configurée apparaît dans le menu *Imprimer* standard d'Android (Chrome, Gmail, lecteur PDF, Galerie, etc.) avec A4 par défaut, choix Couleur / Noir & Blanc, copies et recto-verso.
4. **Application principale** :
   - Carte d'état de l'imprimante (*Prête* / *Hors ligne*) + bouton **Page de test**.
   - Deux gros boutons : **Imprimer un document** (PDF, Word, LibreOffice, Excel, Texte, HTML, RTF) et **Imprimer une photo**.
   - Historique léger des dernières impressions (pour vérifier en un coup d'œil si le document est bien parti).
5. **« Ouvrir avec DadPrinter » (`ACTION_VIEW`)** :
   - Depuis *Téléchargements* ou *Gestionnaire de fichiers* sur PDF, images, DOCX, ODT, XLSX, TXT, HTML, RTF.
6. **Widget écran d'accueil (Jetpack Glance)** :
   - Gros boutons *Imprimer un document* / *Imprimer une photo* + voyant d'état de l'imprimante.
7. **Tuile Paramètres Rapides (`TileService`)** :
   - Accessible depuis le volet déroulant du haut d'Android → ouvre directement la sélection de fichier à imprimer.

---

## 3. Comportement au partage (Mode Confirmation vs Mode 1-clic)

Un interrupteur dans **Paramètres** permet de basculer à tout moment entre les deux comportements :

- **Mode Confirmation sécurisée (par défaut — interrupteur OFF)** :
  - Ouvre une fenêtre épurée affichant : nom du fichier, aperçu de la 1re page, nombre de pages, mode pré-sélectionné (*Noir & Blanc* ou *Couleur*, modifiable d'un tap), sélecteur de copies `- [ 1 ] +`, option recto-verso (si l'imprimante le supporte) et un énorme bouton vert **IMPRIMER**.
- **Mode Impression immédiate 1-clic (interrupteur ON)** :
  - Déclenche l'envoi dès le tap sur le contact, avec un compte à rebours visible de **3 secondes** et un gros bouton **ANNULER** avant le départ effectif vers l'imprimante.

---

## 4. Formats de documents supportés

La détection du type ne se fie jamais uniquement à l'extension ou au MIME type (souvent `*/*` ou `application/octet-stream` sous MIUI/WhatsApp) : elle inspecte d'abord les **magic bytes** et, pour les archives ZIP, la structure interne.

| Catégorie | Formats supportés | Méthode de rendu |
| :--- | :--- | :--- |
| **PDF** | `.pdf` | Natif (`android.graphics.pdf.PdfRenderer` → raster 300 DPI, ou envoi PDF natif selon imprimante) |
| **Images / Photos** | `.jpg`, `.jpeg`, `.png`, `.webp`, `.gif`, `.bmp`, `.heic` | Décodage natif avec orientation EXIF + ajustement propre dans les marges A4 (1 photo par page en partage multiple) |
| **Microsoft Word** | `.docx` (OOXML) | Parseur pur Kotlin (`word/document.xml`, styles, gras/italique/souligné, titres, listes, tableaux, images embarquées, sauts de page) → PDF A4 vectoriel → pipeline d'impression |
| **Word 97-2003** | `.doc` (binaire OLE2) | Lecteur CFB + table des morceaux (CLX) + propriétés de paragraphe (PAPX) : texte, titres (styles 1-9), listes, tableaux, sauts de page, champs (résultat seulement) ; sans mise en forme des caractères |
| **LibreOffice / OpenDocument** | `.odt` (ODF) | Parseur pur Kotlin (`content.xml`, titres, styles, listes, tableaux, images) → PDF A4 |
| **Tableurs Excel** | `.xlsx` (OOXML), `.xls` (BIFF8 97-2003) | Parseurs purs Kotlin (feuilles visibles, chaînes partagées, résultats de formules) ; nombres affichés « à la française » : dates `28/11/2026`, `12,5 %`, `1 290,75 €` → tableaux A4, une feuille par page |
| **PowerPoint** | `.pptx` (OOXML), `.ppt` (97-2003) | Une page par diapositive : titre, puces, zones de texte, tableaux, images (`.pptx`) ; pour `.ppt`, chaîne d'édition courante (persist directory) pour ne jamais imprimer de texte supprimé |
| **Texte & Web** | `.txt`, `.csv`, `.md`, `.html`, `.htm`, `.rtf` | Parseurs dédiés (mise en forme RTF/HTML, tableaux CSV, titres/listes Markdown, texte brut) → PDF A4 |

---

## 5. Compatibilité imprimantes & protocoles

### Parc cible (France)
HP (ENVY, DeskJet, OfficeJet, Smart Tank, LaserJet), Canon (PIXMA, MAXIFY, i-SENSYS), Epson (EcoTank, Expression, WorkForce), Brother (DCP, MFC, HL), Samsung (Xpress/M20xx), Xerox, Lexmark, Kyocera.

### Découverte réseau hybride
1. **JmDNS** (`_ipps._tcp.local.`, `_ipp._tcp.local.`, `_pdl-datastream._tcp.local.`) avec `WifiManager.MulticastLock`.
2. **`NsdManager`** natif Android en parallèle.
3. **Scan rapide du sous-réseau local** (ports TCP 631 / 9100) en secours quand la box ou un répéteur Wi-Fi bloque le multicast mDNS.
4. **Saisie manuelle d'adresse IP** (section *Avancé*).
5. **Relocalisation automatique** : l'imprimante configurée est identifiée par son `printer-uuid` (TXT mDNS `UUID`). Si elle ne répond plus à son adresse (bail DHCP changé), DadPrinter la recherche (mDNS + scan du sous-réseau, 25 s max) à l'impression et à l'ouverture de l'app, puis met à jour l'adresse enregistrée. Une autre imprimante du même modèle n'est jamais choisie.

### Moteur d'impression IPP / IPPS & Formats
- **Protocole** : IPP 1.1 / 2.0 et IPPS (TLS avec mémorisation d'empreinte **TOFU** pour les certificats auto-signés HP).
- **Négociation automatique** à partir de `Get-Printer-Attributes` :
  1. `image/pwg-raster` (PWG 5102.4 — Mopria / IPP Everywhere) : `sgray_8` (N&B réel) / `srgb_8` (Couleur), compression PackBits, gestion du retournement verso (`pwg-raster-document-sheet-back = rotated` / `flipped`).
  2. `image/urf` (Apple Raster / AirPrint V1.4) : `W8` (N&B) / `SRGB24` (Couleur), compression PackBits, gestion recto-verso.
  3. `application/PCLm` (HP / Mopria) : bandes 32 px compressées Flate/JPEG dans un conteneur PDF minimal, gestion verso retourné.
  4. `application/pdf` (natif sur imprimantes qui l'acceptent ; en mode N&B, rasterisation privilégiée si disponible pour garantir 0 consommation d'encre couleur).
  5. `image/jpeg` (ultime secours photo).

---

## 6. Compatibilité multi-Android (Redmi / MIUI / HyperOS, Samsung, etc.)

- **Redmi / Xiaomi (MIUI & HyperOS)** :
  - Double exposition dans la feuille de partage (Direct Share + 2 `<activity-alias>`).
  - Envoi dans un `ForegroundService` (`shortService` sur Android 14+) pour éviter que MIUI tue l'impression en arrière-plan.
  - Copie immédiate des URIs `content://` dans le cache interne à la réception du partage.
  - Carte d'aide dédiée dans *Paramètres* (détectée automatiquement sur Xiaomi/Redmi/POCO) avec boutons directs vers *Paramètres d'impression Android* et *Économie de batterie* de l'app.
- **Compatibilité Android 8.0 (API 26) → Android 15/16 (API 35/36)**.
