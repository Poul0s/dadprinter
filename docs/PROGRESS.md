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
| **Phase 5 — Build Debug & Vérification initiale** | ✅ Terminée | Validation IPPS lecture seule (`Validate-Job` : PWG ✅, URF ✅, PCLm ✅) contre la vraie **HP ENVY 5000 series** + premier test émulateur Android 11 |
| **Phase 6 — Release signée `v1.0.0` (R8 + audit pré-release)** | ✅ Terminée | Corrections d'audit pré-release, keystore RSA-4096 persistant (hors Git), minification R8 + shrink ressources (**2,4 Mo**), signature APK v2+v3 vérifiée, installation & tests complets sans crash sur émulateur Android 11 |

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

### 28/11/2026 — Phase 6 : Vraie Release signée `v1.0.0` (prête pour installation définitive sur Redmi)
- **Correctifs d'audit pré-release** :
  - `PrinterSetupScreen` : déport de `ippClient.getCapabilities(...)` sur `Dispatchers.IO` lors de la sélection d'imprimante + protection anti-double-clic avec indicateur visuel.
  - `PrintJobForegroundService` + `SharePrintActivity` : conservation des fichiers temporaires en cas d'échec pour que le bouton **Réessayer** fonctionne sans perdre le document, et ajout de `onTimeout(startId)` pour la conformité `shortService` Android 14/15.
  - `SharePrintActivity` : forçage visuel en Noir & Blanc si l'imprimante configurée est monochrome uniquement.
  - `MainActivity` : réinitialisation explicite du mode N&B lors du choix document depuis l'écran d'accueil.
  - `SettingsScreen` : affichage de la version installée (`DadPrinter v1.0.0`).
- **Build Release signé + R8** :
  - `versionCode = 1`, `versionName = "1.0.0"`, `isMinifyEnabled = true`, `isShrinkResources = true`, `isDebuggable = false`.
  - Règles ProGuard/R8 complètes (`app/proguard-rules.pro`) préservant `de.gmuth.**`, `javax.jmdns.**`, les enums `com.dadprinter.**` et le widget Glance.
  - Keystore PKCS12 RSA-4096 généré hors Git (`keystore/dadprinter-release.jks` + `keystore.properties`, validité 10 000 jours) pour garantir les futures mises à jour sur place sans désinstaller l'app ni perdre les réglages.
  - **Taille finale APK** : **2,4 Mo** (contre 13 Mo en debug).
  - **Vérification `apksigner`** : schémas **v2 + v3 valides**, certificat `CN=DadPrinter` (`SHA-256: 4a71592e...313c5`).
  - **Test réel de l'APK release minifié sur émulateur Android 11** : installation propre sans flag `DEBUGGABLE`, démarrage à froid en 509 ms, partage PDF vers `ShareBwAlias` (29 ms), partage DOCX vers `ShareColorAlias` (50 ms), contacts Direct Share + PrintService + Widget Glance tous actifs, **0 crash / 0 erreur R8** dans `logcat`.

### 28/11/2026 — Revue complète + tests réels : correctifs `v1.0.1` (`versionCode = 2`)
Banc de test : émulateur Android 15 dédié (heap 192 Mo) + imprimantes IPP virtuelles `ippeveprinter` (HP ENVY couleur A4 `sheet-back=rotated`, HP Color LaserJet 600 dpi seul, URF seul) limitées à `localhost`, fichiers reçus décodés et vérifiés.

Bugs constatés sur la `v1.0.0`, corrigés et revérifiés :
- **Crash du menu « Imprimer » d'Android** à chaque ouverture (`PrintService.generatePrinterId()` appelé hors thread principal) → menu natif désormais fonctionnel de bout en bout.
- **Crash `OutOfMemoryError`** avec les imprimantes couleur 600 dpi seulement (HP Color LaserJet…) → conversion par bandes, `largeHeap`, et erreur lisible au lieu d'un crash. Testé : 4 pages couleur recto-verso à 600 dpi.
- **« Annuler » n'annulait rien** (les 150 pages partaient quand même) + **notification fantôme** « Envoi vers… » → annulation réelle entre les pages et pendant l'envoi, notification « Impression annulée ».
- **Double impression** en mode 1-clic si l'écran tourne → état conservé, 1 seule impression même après 4 rotations.
- **Contacts Direct Share jamais affichés** dans le partage Android (cible = activité sans `ACTION_SEND`) → 2 `share-target` liés aux alias ; les 2 contacts apparaissent en tête du partage.
- **Étape « Imprimante prête ! » sautée** au tout premier lancement (page de test + astuce menu Imprimer).
- **En-tête PWG** : `PageSizeName` écrit à l'offset de `RenderingIntent` (1668 au lieu de 1732).
- **Recto-verso** : transformation du verso indépendante du bord (miroir pour `manual-tumble`) → règles CUPS bord long / bord court ; octet duplex URF aligné sur CUPS (1/2/3).
- Recherche sans fin → message « Aucune imprimante trouvée » + saisie IP après 25 s ; messages d'erreur sans texte technique ; URI IPv6 entre crochets.

### 28/11/2026 — `v1.1.0` (`versionCode = 3`) : anciens formats Office + imprimante retrouvée après changement d'IP
- **Nouveaux formats** (parseurs purs Kotlin, sans dépendance, APK 2,4 Mo) :
  - `CompoundFile` : lecteur OLE2/CFB (FAT, DIFAT, mini-flux) commun aux formats 97-2003.
  - `.doc` (Word 97-2003) : table des morceaux CLX (texte 8 bits cp1252 / UTF-16), champs (résultat seulement), propriétés de paragraphe PAPX → tableaux exacts (lignes via `fTtp`, cellules vides conservées), titres (styles 1-9), listes, sauts de page.
  - `.xls` (Excel 97-2003, BIFF8) : feuilles visibles, table de chaînes partagée découpée en `CONTINUE`, `RK`/`MULRK`, résultats de formules, booléens/erreurs.
  - `.pptx` et `.ppt` : une page par diapositive (titre, puces, zones de texte, tableaux, images `.pptx`) ; `.ppt` suit la chaîne d'édition courante (persist directory) pour ne jamais imprimer de texte supprimé.
  - Valeurs de tableur « à la française » partagées `.xls`/`.xlsx` : `28/11/2026`, `12,5 %`, `1 290,75 €` (avant : numéro de série brut `46354`).
  - Documents protégés par mot de passe (`.doc`/`.xls`/`.ppt` et Office chiffré) → message clair ; lecture ZIP bornée (anti « zip bomb »).
  - Tests : fichiers réels générés par LibreOffice (`src/test/resources/fixtures`), 34 tests JVM verts ; impression réelle des 4 formats sur émulateur Android 15 et redroid Android 11 (rasters décodés et vérifiés).
- **Imprimante retrouvée automatiquement** (`PrinterRelocator`) :
  - Identité stable `printer-uuid` (IPP) / TXT `UUID` (mDNS) enregistrée avec l'imprimante ; les imprimantes configurées en v1.0.x l'apprennent au premier contact.
  - Si l'adresse ne répond plus : recherche mDNS + scan du sous-réseau (25 s max) à l'impression (« Recherche de l'imprimante sur le Wi-Fi… ») et à l'ouverture de l'app, puis mise à jour de l'adresse (id, nom et réglages conservés).
  - Banc Docker (redroid + imprimantes virtuelles changeant d'IP) : 1) mise à jour v1.0.1 → v1.1.0 puis IP `.20` → `.37` : retrouvée à l'ouverture (par modèle, sans UUID) ; 2) IP → `.41:8632` annoncée uniquement en mDNS : retrouvée pendant l'impression, page reçue ; 3) imprimante éteinte + imprimante « voisine » du même modèle : **refusée** (UUID différent), message « Imprimante introuvable ».

### 28/11/2026 — `v1.1.1` (`versionCode = 4`) : imprimante bloquée par un document coincé
- **Constat sur la vraie HP ENVY 5000** : page de test refusée (`server-error-busy`) et accueil « Imprimante occupée » en permanence. Cause : travail n° 46 (`application/PCLm`, envoyé le 14/11 par le service d'impression intégré d'Android du Redmi) resté `processing` à 0 octet reçu pendant deux semaines (détails dans `COMPATIBILITY.md`).
- **Détection** (`IppPrinterClient.getActiveJobs`, `PrinterJobInfo.isStuck`) : travail `processing` depuis au moins 10 min (horloge interne de l'imprimante) sans aucune page imprimée → accueil **« Imprimante bloquée »** (nom et date du document) + bouton rouge **Débloquer l'imprimante**.
- **Déblocage** (`cancelStuckJobs`) : `Cancel-Job` au nom du téléphone d'origine, puis `Cancel-My-Jobs` limité aux mêmes `job-ids` si l'imprimante l'ignore ; chaque réponse est journalisée (logcat `DadPrinter`). Sur la vraie HP, le bouton n'a **pas** suffi (version sans `Cancel-My-Jobs`, réponse non conservée) : il a fallu éteindre/rallumer l'imprimante, ce que l'app conseille alors explicitement. `Cancel-My-Jobs` n'est vérifié que sur l'imprimante simulée.
- **À l'impression** : document coincé retiré automatiquement (sinon conseil d'arrêt/redémarrage immédiat, sans attente inutile) ; imprimante réellement occupée → attente jusqu'à 75 s au lieu d'échouer ; `server-error-busy` / `server-error-not-accepting-jobs` → `PrinterBusyException` → « Imprimante occupée » / « Imprimante bloquée » au lieu d'une erreur vague, sans renvoyer le document une 2e fois.
- **Prévention** (`PrintKeepAwake`) : `PARTIAL_WAKE_LOCK` + verrou Wi-Fi `FULL_HIGH_PERF` pendant toute l'impression (permission `WAKE_LOCK`), pour qu'une mise en veille n'interrompe plus un envoi en laissant un document coincé.
- **Grande police** (Redmi réglé à 145 %) : boutons en hauteur minimale (`heightIn`) au lieu d'une hauteur fixe → plus de texte coupé.
- Tests : 38 tests JVM verts, dont 4 rejouant l'état réel de la HP sur une imprimante simulée (`StuckJobMockServerTest`) ; page de test imprimée sur la vraie HP après redémarrage de l'imprimante.

### 01/12/2026 — `v1.1.2` (`versionCode = 5`) : « Imprimante occupée » affiché alors que le document s'imprimait
- **Constat** : depuis un Pixel 11 Pro relié au réseau de la maison par VPN, un PDF de 2 pages sort bien de la HP ENVY 5000, mais l'app affiche « Imprimante occupée ». L'historique de la HP montre **un seul** travail, terminé avec ses 2 pages. Une fois l'horloge de la HP recalée (elle avance d'environ 31 s), l'erreur s'est affichée environ 20 s après la réception du document, pendant l'impression.
- **Cause** : la HP a répondu au `Print-Job` après plus de 15 s (délai d'attente de l'app). L'ancien `sendWithWakeRetry` a alors **renvoyé le document**, et la HP a refusé cette copie (`server-error-busy`) puisqu'elle imprimait la première. Avec une imprimante qui accepte plusieurs travaux en file, le document serait sorti **deux fois**.
- **Correctif** (`IppPrinterClient.submitJob`) : un document n'est plus jamais renvoyé dès que l'envoi a commencé (seul un échec avant le premier octet, par exemple une imprimante qui se réveille, est retenté). En cas d'échec après l'envoi complet, l'app consulte la file et l'historique de l'imprimante (`Get-Jobs`, même nom, utilisateur `DadPrinter`, créé depuis le début de l'envoi) : travail trouvé → succès normal ; rien trouvé → **« Impression à vérifier »** (regarder si le document est sorti avant de réessayer). Envoi coupé en cours de route → le travail à moitié reçu est annulé (`Cancel-Job`), pour qu'il ne bloque pas l'imprimante comme en v1.1.1.
- Attente de la réponse à `Print-Job` portée de 15 s à 60 s (les autres requêtes restent à 15 s).
- Tests : 43 tests JVM verts, dont 5 nouveaux (`PrintJobRecoveryMockServerTest`) : réponse tardive confirmée par la file sans 2e envoi, ancien travail du même nom ignoré, envoi coupé → travail annulé, imprimante injoignable → 1 seule nouvelle tentative (aucune après annulation). Pas de nouvel essai réel sur la HP (le Pixel n'est pas branché au serveur).

---

## Prochaines étapes (v1.1 / Ajustements après test sur Redmi & HP)
1. Installer `releases/DadPrinter-v1.0.0-release.apk` sur le **Redmi** du foyer, configurer la **HP ENVY 5000** et imprimer une vraie page de test + un partage depuis WhatsApp/Gmail.
2. Ajuster si besoin l'ergonomie (taille boutons, délai du mode 1-clic, rendu de documents DOCX/XLSX complexes) — les futures versions (`versionCode = 2+`) se mettront à jour directement par-dessus `v1.0.0` grâce au même keystore.
3. Évolutions possibles : fallback RAW Socket 9100 (très vieilles imprimantes sans IPP), multi-imprimantes, impression de texte/liens web partagés, USB OTG.
