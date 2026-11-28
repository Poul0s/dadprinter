# Architecture Technique — DadPrinter

## 1. Structure multi-modules Gradle

Le projet est découpé en **2 modules** pour isoler totalement le moteur d'impression et les parseurs de documents (testables rapidement sur JVM sans émulateur) des intégrations Android :

```text
dadprinter/
├── docs/                       # Documentation vivante (SPECS, ARCHITECTURE, PROGRESS, COMPATIBILITY)
├── printing-core/              # Librairie Kotlin pure JVM (zéro dépendance Android)
│   └── src/
│       ├── main/kotlin/com/dadprinter/core/
│       │   ├── model/          # PrinterInfo, PrinterCapabilities, PrintOptions, PrinterStatus, RichDocument
│       │   ├── detector/       # DocumentTypeDetector (magic bytes + inspection ZIP OOXML/ODF)
│       │   ├── document/       # DocxParser, OdtParser, XlsxParser, RtfParser, HtmlParser, PlainTextParser, CsvParser
│       │   ├── raster/         # RasterPage, ColorMode, BackSideTransform, PackBitsCodec, PwgRasterEncoder, UrfEncoder, PclmEncoder
│       │   └── ipp/            # IppPrinterClient (de.gmuth:ipp-client), FormatNegotiator, PrinterStatusTranslator, TofuSslFactory
│       └── test/kotlin/        # Tests unitaires complets + MockIppServer + fixture HP ENVY 5000
└── app/                        # Application Android (Kotlin + Jetpack Compose + Material 3)
    └── src/main/
        ├── AndroidManifest.xml # PrintService, 2 ActivityAlias, ACTION_VIEW, ForegroundService, Widget, Quick Tile
        ├── res/xml/            # shortcuts.xml (share-target), printservice.xml, widget_info.xml
        └── kotlin/com/dadprinter/app/
            ├── data/           # PrinterPreferencesRepository (DataStore), PrintHistory, AppContainer
            ├── discovery/      # HybridPrinterDiscovery (JmDNS + NsdManager + LAN TCP 631 scan)
            ├── render/         # DocumentRenderEngine (PdfRenderer, ImageDecoder, RichDocumentPdfRenderer → A4 PDF/Bitmaps)
            ├── pipeline/       # PrintJobOrchestrator (copie URI, détection, rendu, encodage, envoi IPP, retry)
            ├── service/        # PrintJobForegroundService, DadPrinterPrintService, QuickPrintTileService
            ├── shortcuts/      # DirectShareManager (publication 2 contacts N&B & Couleur)
            ├── widget/         # DadPrinterWidget (Jetpack Glance)
            └── ui/             # Theme haute lisibilité, Onboarding, Home, SharePrintActivity, Settings, PrinterPicker
```

---

## 2. Pipeline d'impression de bout en bout

```mermaid
flowchart LR
    A["Entrée<br/>Partage / PrintService / App / Ouvrir avec"] --> B["Copie locale +<br/>DocumentTypeDetector<br/>(Magic Bytes)"]
    B -->|PDF| D["PdfRenderer<br/>(Pages A4 300 DPI)"]
    B -->|Image/Photos| E["ImageDecoder / EXIF<br/>(Cadrage A4 300 DPI)"]
    B -->|DOCX / ODT / XLSX<br/>RTF / HTML / TXT / CSV| C["Parseurs pur Kotlin<br/>→ RichDocument AST"]
    C --> F["RichDocumentPdfRenderer<br/>(PdfDocument A4 vectoriel)"]
    F --> D
    D --> G{"FormatNegotiator<br/>(selon Get-Printer-Attributes)"}
    E --> G
    G -->|PWG Raster| H["PwgRasterEncoder<br/>(sGray8 / sRGB8 + verso)"]
    G -->|URF AirPrint| I["UrfEncoder<br/>(W8 / SRGB24 + verso)"]
    G -->|HP PCLm| J["PclmEncoder<br/>(Bandes 32px Flate)"]
    G -->|PDF natif| K["Flux PDF direct"]
    H --> L["IppPrinterClient<br/>(IPP / IPPS + TOFU TLS)"]
    I --> L
    J --> L
    K --> L
    L --> M["Imprimante LAN<br/>(HP, Canon, Epson, Brother…)"]
```

---

## 3. Spécifications des encodeurs raster (`:printing-core`)

### A. PWG Raster (`image/pwg-raster`, PWG 5102.4)
- En-tête de fichier : 4 octets `"RaS2"`.
- Pour chaque page : en-tête de **1796 octets** big-endian contenant `MediaColor`, `MediaType`, `Duplex`, `HWResolution` (300x300 DPI), `cupsWidth`, `cupsHeight`, `cupsBitsPerColor` (8), `cupsBitsPerPixel` (8 en N&B, 24 en Couleur), `cupsBytesPerLine`, `cupsColorSpace` (`18` = sGray, `19` = sRGB), `cupsNumColors` (`1` ou `3`), `CrossFeedTransform` & `FeedTransform` (pour verso), etc.
- Compression de lignes : algorithme **PWG PackBits** (répétition de lignes identiques + RLE par pixel sur chaque ligne).

### B. Apple Raster / URF (`image/urf`, UNIRAST)
- En-tête de fichier : 8 octets `"UNIRAST\0"` + nombre de pages en `uint32` big-endian.
- Pour chaque page : en-tête de **32 octets** (`bitsPerPixel` 8 ou 24, `colorSpace` 0 = luminance / 1 = sRGB, `duplex` 0/1/2, `quality` 4 = normal, `width`, `height`, `resolution` 300 DPI).
- Compression : même codec **PackBits** pixel par pixel avec compteur de répétition de lignes.

### C. HP PCLm (`application/PCLm`)
- Conteneur PDF 1.7 minimaliste spécifique Mopria/HP :
  - Chaque page A4 (en points PostScript `595 x 842`) est découpée en bandes horizontales (`stripHeight` = 32 px par défaut, ou `pclm-strip-height-preferred` annoncé par l'imprimante).
  - Chaque bande est encodée en `FlateDecode` (sans perte, texte ultra net) ou JPEG, avec `/ColorSpace /DeviceGray` (N&B) ou `/DeviceRGB` (Couleur).
  - Permet d'imprimer sur les imprimantes HP qui privilégient ou exigent PCLm.

### D. Gestion du recto-verso (`two-sided-long-edge` / `two-sided-short-edge`)
- De nombreuses imprimantes jet d'encre HP (dont la **HP ENVY 5000 series** vérifiée sur le réseau) annoncent :
  - `pwg-raster-document-sheet-back = rotated`
  - `pclm-raster-back-side = rotated`
- Lorsque le recto-verso est activé, le moteur applique automatiquement sur les pages paires (2, 4, 6…) la transformation verso demandée, selon les mêmes règles que CUPS (`cupsRasterInitPWGHeader`) qui dépendent du bord de reliure : bord long → `rotated` = rotation 180°, `flipped` = retournement vertical, `manual-tumble` = aucune ; bord court → `rotated` = aucune, `flipped` = miroir horizontal, `manual-tumble` = rotation 180°.

---

## 4. Conversion de documents bureautiques (sans dépendance lourde)

Plutôt que d'embarquer Apache POI (~30 Mo, incompatible avec Android sans rustines) ou LibreOffice (~100 Mo), `:printing-core` parse directement les formats ouverts en pur Kotlin (`java.util.zip` + XML standard) vers un arbre intermédiaire **`RichDocument`** :

- **Blocs** : `Heading(level, runs)`, `Paragraph(runs, alignment)`, `BulletList(items, ordered)`, `Table(rows, headerRow)`, `EmbeddedImage(bytes, widthHint)`, `HorizontalRule`, `PageBreak`.
- **Styles inline (`TextRun`)** : texte, gras, italique, souligné, monospace, couleur optionnelle.
- Dans `:app`, `RichDocumentPdfRenderer` met en page ce `RichDocument` en **PDF A4 vectoriel multi-pages** via `android.graphics.pdf.PdfDocument` + `StaticLayout` + `Canvas` (fonctionne hors thread UI, dans un `Service` ou `PrintService`, sans jamais dépendre de `WebView`).

---

## 5. Intégration système Android

- **Direct Share (`shortcuts.xml` + `ShortcutManagerCompat`)** :
  - Catégorie `com.dadprinter.app.category.DOCUMENT_SHARE_TARGET` acceptant `application/pdf`, `image/*`, `text/*`, `application/vnd.openxmlformats-officedocument.*`, `application/vnd.oasis.opendocument.*`, `application/rtf`, `application/octet-stream`, `*/*`.
  - 2 raccourcis dynamiques long-lived : `dadprinter_bw` (*« Imprimer — Noir & Blanc »*, rank 0) et `dadprinter_color` (*« Imprimer — Couleur »*, rank 1).
- **Double `activity-alias`** :
  - `.ShareBwAlias` (*« Imprimer N&B »*, icône monochrome)
  - `.ShareColorAlias` (*« Imprimer Couleur »*, icône couleur)
  - Tous deux routent vers `SharePrintActivity` en passant le mode couleur choisi dans l'Intent.
- **Service d'impression (`DadPrinterPrintService`)** :
  - Expose l'imprimante configurée (+ les imprimantes découvertes sur le LAN) dans le spouleur natif Android.
  - Convertit le `PrintJob` Android (qui fournit un PDF via `ParcelFileDescriptor`) à travers le même `PrintJobOrchestrator` que le partage.
- **Foreground Service (`PrintJobForegroundService`)** :
  - Déclaré `android:foregroundServiceType="shortService"` (compatible Android 14/15/16 sans friction de permission supplémentaire).
  - Affiche la progression page par page + action *Annuler* dans la notification.
