# Journal d'avancement — DadPrinter

Ce fichier trace l'état exact du projet phase par phase pour permettre une reprise immédiate après un `/compact` ou entre deux sessions.

---

## État global

| Phase | Statut | Résumé |
| :--- | :--- | :--- |
| **Phase 0 — Specs & Documentation** | ✅ Terminée | `SPECS.md`, `ARCHITECTURE.md`, `COMPATIBILITY.md`, `PROGRESS.md`, `README.md`, profil réel HP ENVY 5000 relevé en lecture seule |
| **Phase 1 — Socle Gradle & `:printing-core`** | ⏳ À faire | Projet multi-modules, encodeurs PWG/URF/PCLm, client IPP/IPPS TOFU, détecteur magic bytes, parseurs DOCX/ODT/XLSX/RTF/HTML/TXT/CSV, tests JVM + MockIppServer |
| **Phase 2 — Couche Android (Découverte, Rendu, DataStore)** | ⏳ À faire | Découverte hybride (JmDNS + NsdManager + scan LAN), `DocumentRenderEngine` + `RichDocumentPdfRenderer`, DataStore + historique |
| **Phase 3 — UI ultra-simple & Paramètres** | ⏳ À faire | Onboarding guidé, Home ultra-simple, SharePrintActivity (mode confirmation + toggle mode 1-clic), Settings + aide Redmi/MIUI |
| **Phase 4 — « Accès partout » (Direct Share, Aliases, PrintService, Widget, Tile)** | ⏳ À faire | 2 contacts Direct Share (N&B / Couleur), 2 `<activity-alias>`, `DadPrinterPrintService`, `PrintJobForegroundService`, Widget Glance, Tuile Paramètres Rapides |
| **Phase 5 — Build APK, Tests & Vérification Émulateur** | ⏳ À faire | `./gradlew test assembleDebug`, validation IPP read-only (`Validate-Job`), installation & vérification sur émulateur Android (`redroid11`) |

---

## Décisions actées avec l'utilisateur (28/11/2026)

- **Nom de l'application** : **DadPrinter**.
- **Comportement au partage** : les **deux modes** (Confirmation sécurisée / Impression immédiate 1-clic avec annulation 3s) contrôlés par un interrupteur On/Off dans **Paramètres**.
- **Formats de documents** : PDF + Images/Photos + **DOCX, ODT, XLSX, RTF, HTML, TXT, CSV, Markdown**.
- **Matériel cible prioritaire** :
  - Téléphone : **Redmi** (Xiaomi MIUI / HyperOS).
  - Imprimante réseau réelle présente : **HP ENVY 5000 series** (`ipps://HPB00CD1ACA497.local:631/ipp/print`, formats `image/pwg-raster`, `image/urf`, `application/PCLm`, `image/jpeg`, pas de PDF natif, recto-verso `rotated`).
- **Git & Doc** : commits réguliers par jalon + fichiers Markdown de suivi dans `docs/`.

---

## Historique détaillé des jalons

### 28/11/2026 — Phase 0 : Specs, Architecture & Analyse réseau HP ENVY 5000
- Relevé lecture seule des attributs IPP de la `HP ENVY 5000 series` du réseau local (aucune impression envoyée).
- Rédaction de `docs/SPECS.md`, `docs/ARCHITECTURE.md`, `docs/COMPATIBILITY.md`, `docs/PROGRESS.md` et `README.md`.
- Environnement de build vérifié : JDK 17, Android SDK 35 & 36, Build Tools 35.0.0 & 36.0.0, Gradle 8.14.6 en cache, émulateur `redroid11_x86_64` accessible via `adb`.
