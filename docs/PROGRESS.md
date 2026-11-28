# Journal d'avancement — DadPrinter

Ce fichier trace l'état exact du projet phase par phase pour permettre une reprise immédiate après un `/compact` ou entre deux sessions.

---

## État global

| Phase | Statut | Résumé |
| :--- | :--- | :--- |
| **Phase 0 — Specs & Documentation** | ✅ Terminée | `SPECS.md`, `ARCHITECTURE.md`, `COMPATIBILITY.md`, `PROGRESS.md`, `USER_GUIDE.md`, `README.md` |
| **Phase 1 — Socle Gradle & `:printing-core`** | ✅ Terminée | Projet multi-modules, encodeurs streaming PWG/URF/PCLm, client IPP/IPPS TOFU, détecteur magic bytes, parseurs DOCX/ODT/XLSX/RTF/HTML/TXT/CSV/MD, **21/21 tests JVM verts** |
| **Phase 2 — Couche Android (Découverte, Rendu, DataStore)** | ✅ Terminée | `HybridPrinterDiscovery` (JmDNS + NsdManager + scan LAN /24 + IP manuelle), `DocumentRenderEngine` + `RichDocumentPdfRenderer` (A4 vectoriel), `PrinterPreferencesRepository` (DataStore + TOFU + historique) |
| **Phase 3 — UI ultra-simple & Paramètres** | ✅ Terminée | `PrinterSetupScreen`, `HomeScreen`, `SharePrintActivity` (mode confirmation + toggle **On/Off 1-clic immédiat**), `SettingsScreen` + aide dédiée Redmi/MIUI/HyperOS |
| **Phase 4 — « Accès partout »** | ✅ Terminée | 2 contacts Direct Share (`Imprimer N&B` / `Imprimer Couleur`), 2 `<activity-alias>` secours MIUI, `DadPrinterPrintService`, `PrintJobForegroundService` (`shortService`), Widget Glance, Tuile Paramètres Rapides, `ACTION_VIEW` |
| **Phase 5 — Build APK & Vérification réelle** | ✅ Terminée | `app-debug.apk` compilé, installé & vérifié sans crash sur émulateur Android 11 (`redroid11`) + validation IPPS en lecture seule (`Validate-Job` : PWG ✅, URF ✅, PCLm ✅) contre la vraie **HP ENVY 5000 series** du réseau |

---

## Décisions actées avec l'utilisateur (28/11/2026)

- **Nom de l'application** : **DadPrinter**.
- **Comportement au partage** : les **deux modes** (Confirmation sécurisée / Impression immédiate 1-clic avec annulation 3 s) contrôlés par un interrupteur On/Off dans **Paramètres**.
- **Formats de documents** : PDF + Images/Photos + **DOCX, ODT, XLSX, RTF, HTML, TXT, CSV, Markdown**.
- **Matériel cible prioritaire** :
  - Téléphone : **Redmi** (Xiaomi MIUI / HyperOS).
  - Imprimante réseau réelle vérifiée : **HP ENVY 5000 series** (`ipps://192.168.1.166:631/ipp/print`).
- **Git & Doc** : commits réguliers par jalon + fichiers Markdown de suivi dans `docs/`.

---

## Historique détaillé des jalons

### 28/11/2026 — Phase 0 : Specs, Architecture & Analyse HP ENVY 5000
- Relevé lecture seule des attributs IPP de la `HP ENVY 5000 series` (`192.168.1.166`).
- Rédaction de `docs/SPECS.md`, `docs/ARCHITECTURE.md`, `docs/COMPATIBILITY.md`, `docs/PROGRESS.md`, `README.md`.

### 28/11/2026 — Phase 1 : Module `:printing-core` (pur Kotlin JVM)
- Encodeurs raster streaming basse mémoire : `PwgRasterEncoder` (PWG 5102.4), `UrfEncoder` (AirPrint UNIRAST), `PclmEncoder` (HP PCLm 32 px Flate) avec codec `PackBitsCodec` vérifié en aller-retour bit-à-bit et retournement recto-verso `rotated` / `flipped` / `manual-tumble`.
- `DocumentTypeDetector` basé sur magic bytes + inspection ZIP (`word/document.xml`, `content.xml`, `xl/workbook.xml`).
- `OfficeDocumentParser` (DOCX, ODT, XLSX, RTF avec échappements français Windows-1252, HTML avec entités françaises, CSV `;`/`,`, Markdown, Texte brut).
- `IppPrinterClient` (`de.gmuth:ipp-client:3.5.1`) + `TofuSslContext` + `FormatNegotiator` + `PrinterStatusTranslator`.
- **21/21 tests unitaires JVM passés** (incluant `IppPrinterClientMockServerTest` sur vrai serveur IPP local embarqué).

### 28/11/2026 — Phases 2 à 4 : Application Android `:app`
- `HybridPrinterDiscovery` (JmDNS + MulticastLock + NsdManager + scan sous-réseau TCP 631 + IP manuelle).
- `RichDocumentPdfRenderer` (PDF A4 vectoriel multi-pages + génération de Page de test DadPrinter) & `DocumentRenderEngine` (copie immédiate URI cache privé, EXIF, rendu 1 page à la fois basse RAM).
- `PrintJobOrchestrator` + `PrintJobForegroundService` (`shortService` Android 14+, retry réveil imprimante en veille).
- `DirectShareManager` (2 contacts `dadprinter_contact_bw` & `dadprinter_contact_color`) + 2 `<activity-alias>` (`ShareBwAlias` & `ShareColorAlias`) + `DadPrinterPrintService` + `DadPrinterWidget` (Glance) + `QuickPrintTileService`.
- UI Compose Material 3 haute lisibilité (`PrinterSetupScreen`, `HomeScreen`, `SharePrintActivity`, `SettingsScreen`) avec icônes vectorielles légères (`DadIcons.kt`) sans la dépendance lourde `material-icons-extended`.

### 28/11/2026 — Phase 5 : Build APK & Vérifications réelles
- **Test live IPPS lecture seule sur la vraie HP ENVY 5000 (`192.168.1.166:631`)** :
  - Connexion TLS auto-signée TOFU : **OK**
  - `Get-Printer-Attributes` : **HP ENVY 5000 series**, duplex `ROTATED` détecté
  - `FormatNegotiator` : sélectionne `PWG_RASTER` 300 DPI `MONOCHROME`
  - `Validate-Job` (0 page imprimée) : **`PWG=true`, `URF=true`, `PCLm=true`** ✅
  - Particularité firmware HP détectée et corrigée : `printer-state=processing` + `spool-area-full-report` + `printer-is-accepting-jobs=false` traité comme `BUSY` calme au lieu d'une erreur bloquante.
- **Test sur émulateur Android 11 (`redroid11_x86_64`)** :
  - Installation APK (`app/build/outputs/apk/debug/app-debug.apk`) + lancement `MainActivity` : **0 crash**
  - `dumpsys shortcut` : les 2 contacts Direct Share (`Imprimer N&B` / `Imprimer Couleur`) sont bien publiés
  - `cmd package query-activities SEND application/pdf` : `ShareBwAlias` et `ShareColorAlias` bien résolus
  - `dumpsys print` : `DadPrinterPrintService` bien enregistré.

---

## Prochaines étapes (v0.2 / Ajustements sur Redmi & HP)
1. Tester l'APK directement sur le **Redmi** du foyer (partage depuis WhatsApp/Gmail + test réel d'une page de test sur la **HP ENVY 5000**).
2. Ajuster si besoin l'ergonomie (taille boutons, délai du mode 1-clic, rendu de documents DOCX/XLSX complexes).
3. Évolutions possibles : fallback RAW Socket 9100 (très vieilles imprimantes sans IPP), multi-imprimantes, build release minifié R8 (~5 Mo) signé.
