<div align="center">

<img src="assets/icon.svg" width="96" height="96" alt="DadPrinter icon">

# DadPrinter

**Imprimer sur Android aussi simplement qu'envoyer un message à un contact.**

*Ultra-simple · Sans publicité · Sans compte · 100 % réseau local Wi-Fi*

![Version](https://img.shields.io/badge/version-1.1.2-1D4ED8?style=flat-square)
![Android](https://img.shields.io/badge/Android-8.0%2B%20(API%2026%2B)-3DDC84?style=flat-square&logo=android&logoColor=white)
![Kotlin](https://img.shields.io/badge/Kotlin-Jetpack%20Compose-7F52FF?style=flat-square&logo=kotlin&logoColor=white)
![Protocoles](https://img.shields.io/badge/IPP%20%2F%20IPPS-PWG%20%C2%B7%20URF%20%C2%B7%20PCLm%20%C2%B7%20PDF-0F766E?style=flat-square)
![APK](https://img.shields.io/badge/APK%20Release-~2%2C4%20Mo-334155?style=flat-square)

[Guide d'utilisation](docs/USER_GUIDE.md) · [Spécifications](docs/SPECS.md) · [Architecture](docs/ARCHITECTURE.md) · [Compatibilité](docs/COMPATIBILITY.md) · [Avancement](docs/PROGRESS.md)

</div>

---

## Pourquoi DadPrinter ?

Imprimer un PDF reçu sur WhatsApp, une photo ou un document Word depuis un smartphone Android tourne souvent au casse-tête : applications constructeurs remplies de comptes obligatoires, publicités, menus cachés, format *US Letter* par défaut ou impressions bloquées sans explication.

**DadPrinter** règle tout cela d'un coup :
- **Pensée pour tout le monde** (parents, seniors, usage quotidien) : gros boutons lisibles (compatibles grandes polices jusqu'à 145 %+), zéro jargon technique, messages d'erreur traduits en actions concrètes en français.
- **Zéro cloud, zéro pub, zéro pistage** : aucune permission GPS, aucun accès global au stockage, tout reste sur votre Wi-Fi local.
- **Compatible avec les imprimantes Wi-Fi grand public** : HP (ENVY, DeskJet, OfficeJet, Smart Tank, LaserJet), Canon (PIXMA, MAXIFY, i-SENSYS), Epson (EcoTank, WorkForce), Brother, Samsung, Xerox, Lexmark, Kyocera…

---

## Imprimer depuis partout

Une fois l'imprimante configurée (découverte automatique en quelques secondes), DadPrinter s'intègre à **7 endroits** sur Android :

| Point d'accès | Utilisation |
| :--- | :--- |
| **Partage façon « Contact »** *(Direct Share)* | Deux cibles dédiées **Imprimer N&B** et **Imprimer Couleur** directement dans la feuille de partage (WhatsApp, Gmail, Fichiers, Galerie…). |
| **Double icône de secours** *(MIUI / HyperOS)* | Deux `<activity-alias>` distincts garantissent la présence des boutons **Imprimer N&B** et **Imprimer Couleur** même sur Xiaomi / Redmi / POCO. |
| **Menu « Imprimer » natif Android** | Service `PrintService` intégré dans Chrome, Gmail, lecteurs PDF et Galerie, avec **A4 pré-réglé par défaut**. |
| **Écran d'accueil de l'application** | État de l'imprimante en un coup d'œil, **Page de test**, deux gros boutons (*Imprimer un document* / *Imprimer une photo*) et historique récent. |
| **Ouvrir avec DadPrinter** | Directement depuis *Téléchargements* ou n'importe quel gestionnaire de fichiers (`ACTION_VIEW`). |
| **Widget écran d'accueil** | Widget Jetpack Glance pour lancer une impression en un tap depuis l'écran d'accueil. |
| **Tuile Paramètres Rapides** | Accès direct depuis le volet déroulant d'Android (`TileService`). |

### Deux modes au partage (réglables dans les Paramètres)

- **Mode Confirmation sécurisée *(par défaut)*** : affiche un aperçu de la première page, le nombre de pages, le choix *Noir & Blanc / Couleur*, le nombre de copies, le recto-verso et un grand bouton **IMPRIMER**.
- **Mode 1-clic immédiat** : déclenche l'impression dès le tap sur le contact, avec un compte à rebours visible de **3 secondes** et un gros bouton **Annuler**.

---

## Formats supportés

DadPrinter détecte les fichiers par leurs **magic bytes** et leur structure interne (utile quand WhatsApp ou MIUI envoie `*/*` ou `application/octet-stream`). Tous les parseurs bureautiques sont écrits en **pur Kotlin**, sans dépendance lourde (~2,4 Mo l'APK final).

| Catégorie | Extensions | Détails du rendu |
| :--- | :--- | :--- |
| **PDF** | `.pdf` | Rendu natif `PdfRenderer` 300 DPI (ou envoi PDF direct selon imprimante) |
| **Photos & Images** | `.jpg`, `.jpeg`, `.png`, `.webp`, `.gif`, `.bmp`, `.heic` | Orientation EXIF automatique, cadrage propre sur A4 (1 photo par page en partage multiple) |
| **Microsoft Word** | `.docx`, `.doc` *(97-2003)* | Titres, styles, listes, tableaux, sauts de page, images embarquées (`.docx`) |
| **Microsoft Excel** | `.xlsx`, `.xls` *(BIFF8)* | Feuilles visibles, résultats de formules, formatage à la française (`28/11/2026`, `12,5 %`, `1 290,75 €`) |
| **PowerPoint** | `.pptx`, `.ppt` *(97-2003)* | Une page par diapositive : titres, puces, zones de texte, tableaux, images (`.pptx`) |
| **LibreOffice** | `.odt` | Titres, styles, listes, tableaux, images embarquées |
| **Texte & Web** | `.rtf`, `.html`, `.htm`, `.md`, `.csv`, `.txt` | Mise en forme RTF/HTML, tableaux CSV, titres/listes Markdown, texte brut |

---

## Fiabilité & Compatibilité imprimantes

- **Protocoles IPP 1.1/2.0 & IPPS (TLS TOFU)** : mémorisation sécurisée de l'empreinte des certificats auto-signés utilisés par la majorité des imprimantes domestiques.
- **Négociation automatique & encodeurs natifs basse mémoire** :
  - **`image/pwg-raster`** (Mopria / IPP Everywhere) — vrai monochrome `sgray_8` (zéro encre couleur gaspillée) ou `srgb_8`, compression PackBits
  - **`image/urf`** (Apple AirPrint UNIRAST)
  - **`application/PCLm`** (HP / Mopria, bandes Flate nettes pour le texte)
  - **`application/pdf`** & **`image/jpeg`**
  - Format **A4 par défaut** (`iso_a4_210x297mm`) et gestion exacte du **recto-verso** selon les règles CUPS (`rotated`, `flipped`, `manual-tumble`).
- **Imprimante retrouvée automatiquement si son IP change** : identifiée par son `printer-uuid`, DadPrinter la relocalise via mDNS + scan local sans jamais la confondre avec une autre imprimante du même modèle.
- **Imprimante occupée ou bloquée** : détecte les travaux coincés dans la file, propose un bouton **Débloquer l'imprimante** (ou des consignes claires si un redémarrage matériel s'impose) et patiente automatiquement quand elle termine un autre document.
- **Envoi fiable sans double impression** : maintient le téléphone et le Wi-Fi éveillés pendant l'envoi (`WAKE_LOCK` + `WifiLock`), annule un envoi coupé en cours de route, et vérifie la file de l'imprimante (`Get-Jobs`) en cas de réponse tardive afin de **ne jamais imprimer deux fois le même document**.

---

## Architecture

Le projet est découpé en **2 modules Gradle** pour garder le moteur d'impression et les parseurs 100 % indépendants d'Android et couverts par des tests unitaires JVM rapides :

```mermaid
flowchart LR
    A["Entrée<br/>Partage · PrintService · App · Widget · Tuile"] --> B["Détection Magic Bytes<br/>& Copie locale"]
    B -->|PDF| D["PdfRenderer<br/>(A4 · 300 DPI)"]
    B -->|Images| E["ImageDecoder + EXIF<br/>(A4 · 300 DPI)"]
    B -->|DOCX/DOC · XLSX/XLS<br/>PPTX/PPT · ODT · RTF/HTML/TXT| C["Parseurs pur Kotlin<br/>(:printing-core)"]
    C --> F["RichDocumentPdfRenderer<br/>(PDF A4 vectoriel)"]
    F --> D
    D --> G{"FormatNegotiator"}
    E --> G
    G -->|PWG / URF / PCLm / PDF| H["Encodeurs Streaming<br/>+ Recto-Verso"]
    H --> I["IppPrinterClient<br/>(IPP / IPPS · TOFU)"]
    I --> J["Imprimante Wi-Fi"]
```

```text
dadprinter/
├── printing-core/   # Librairie Kotlin pur JVM : IPP/IPPS, encodeurs PWG/URF/PCLm, parseurs bureautiques, tests mock IPP
├── app/             # Application Android (Jetpack Compose, Material 3, PrintService, Direct Share, Glance Widget, Tile)
└── docs/            # Guide utilisateur, spécifications, architecture, matrice de compatibilité et journal de versions
```

---

## Compilation & Tests

### Prérequis
- **JDK 17**
- **Android SDK 35+** (`ANDROID_HOME` configuré ou `sdk.dir` dans `local.properties`)

### Commandes

```bash
# Lancer les tests unitaires du moteur d'impression et des parseurs (JVM, sans émulateur)
./gradlew :printing-core:test --no-daemon

# Compiler l'APK Debug
./gradlew :app:assembleDebug --no-daemon

# Compiler l'APK Release (minifié R8, ~2,4 Mo)
./gradlew :app:assembleRelease --no-daemon
```

> **Signature Release** : l'étape `assembleRelease` lit `keystore.properties` à la racine du projet (`storeFile`, `storePassword`, `keyAlias`, `keyPassword`) ou les variables d'environnement `DADPRINTER_KEYSTORE_PATH`, `DADPRINTER_KEYSTORE_PASSWORD`, `DADPRINTER_KEY_ALIAS` et `DADPRINTER_KEY_PASSWORD`. Les répertoires `keystore/`, `releases/` et `keystore.properties` sont ignorés par Git.

---

## Documentation

- [Guide d'installation & d'utilisation](docs/USER_GUIDE.md) *(incluant les réglages Xiaomi / Redmi MIUI & HyperOS)*
- [Spécifications fonctionnelles & techniques](docs/SPECS.md)
- [Architecture technique](docs/ARCHITECTURE.md)
- [Compatibilité Imprimantes & Android](docs/COMPATIBILITY.md)
- [Journal d'avancement & versions](docs/PROGRESS.md)
