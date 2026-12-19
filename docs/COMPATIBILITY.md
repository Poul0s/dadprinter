# Compatibilité Imprimantes & Android — DadPrinter

## 1. Imprimante de référence vérifiée sur le réseau local

Le 28/11/2026, une interrogation **en lecture seule** (`Get-Printer-Attributes` via IPPS) a permis de relever le profil réel de l'imprimante de test présente sur le réseau :

- **Modèle** : `HP ENVY 5000 series` (`HPACA497`)
- **URIs annoncées** :
  - `ipp://HPB00CD1ACA497.local/ipp/print`
  - `ipps://HPB00CD1ACA497.local:631/ipp/print`
- **Versions IPP** : `1.0`, `1.1`, `2.0`
- **Formats acceptés (`document-format-supported`)** :
  - `image/pwg-raster` ✅ (`sgray_8`, `srgb_8`, `300dpi`/`600dpi`, `sheet-back = rotated`)
  - `image/urf` ✅ (`V1.4`, `RS300-600`, `SRGB24`, `W8-16`, `DM3` duplex rotated)
  - `application/PCLm` ✅ (`300dpi`/`600dpi`, `strip-height = 32`, `jpeg/flate/rle`, `back-side = rotated`)
  - `image/jpeg` ✅
  - `application/vnd.hp-PCL`, `application/octet-stream`
  - **`application/pdf` : NON SUPPORTÉ** ⚠️ (confirme l'importance critique des encodeurs PWG Raster / URF / PCLm !)
- **Couleur** : `color-supported = true`, modes `auto`, `auto-monochrome`, `monochrome`, `color`, `process-monochrome`
- **Recto-verso** : `one-sided`, `two-sided-long-edge`, `two-sided-short-edge`
- **Papier par défaut** : `iso_a4_210x297mm` (A4)
- **Particularité observée sur le statut** :
  - `printer-state-reasons = spool-area-full-report` : suffixe `-report` purement informatif (ne bloque pas l'impression et ne doit pas afficher d'erreur à l'utilisateur).
  - En état `processing` + `spool-area-full-report`, le firmware HP ENVY renvoie `printer-is-accepting-jobs = false` : il accepte `Validate-Job` mais **refuse `Print-Job` (`server-error-busy`)**. `PrinterStatusTranslator` affiche *« Imprimante occupée »* et DadPrinter attend jusqu'à 75 s que l'autre document se termine avant d'envoyer le sien.
- **Document coincé (constaté le 28/11/2026, firmware `VERBASPP1N003.2421A.00`)** :
  - Un travail `application/PCLm` envoyé le 14/11 par le service d'impression intégré d'Android du Redmi (`job-originating-user-name = 25057RN09E`) est resté `processing` deux semaines avec `job-k-octets-processed = 0` et `job-impressions-completed = 0`. Pendant tout ce temps, l'imprimante semblait inactive mais refusait tout autre document.
  - Le bouton « Débloquer l'imprimante » (`Cancel-Job` au nom du téléphone d'origine) **n'a pas libéré** l'imprimante (réponse non conservée) ; redémarrer le téléphone non plus. Seul un **arrêt/redémarrage de l'imprimante** a vidé la file.
  - Après redémarrage : historique des travaux vidé, numéros repartant à 1, horloge revenue au `01/01/2014`. L'âge d'un travail se calcule donc avec l'horloge interne (`job-printer-up-time - time-at-creation`), jamais avec les dates.
  - Opérations utiles annoncées : `Cancel-Job`, `Cancel-My-Jobs` (`job-ids-supported = true`), `Create-Job`, `Send-Document`, `Close-Job` ; `multiple-operation-time-out = 120` s (`process-job`).
- **Réponse tardive à `Print-Job` (constatée le 01/12/2026, Pixel 11 Pro relié à la maison par VPN)** :
  - Un PDF de 2 pages a été reçu et imprimé (un seul travail, 2 pages), mais la HP a mis **plus de 15 s** à répondre au `Print-Job`. Le renvoi automatique de l'époque a été refusé (`server-error-busy`) puisque l'imprimante traitait le premier envoi.
  - La HP liste les travaux terminés (`which-jobs = completed`) avec `job-name`, `job-originating-user-name = DadPrinter`, `time-at-creation` et `job-printer-up-time`. DadPrinter s'en sert pour confirmer une réception quand la réponse se perd (`IppPrinterClient.submitJob`).
  - L'horloge de la HP (`printer-current-time`) avançait d'environ 31 s : comparer des dates entre téléphone et imprimante n'est pas fiable, l'âge se calcule toujours avec l'horloge interne.
- **Validation IPPS réelle en lecture seule (`IppPrinterClient.validateJob`, 0 page imprimée)** :
  - Connexion `ipps://192.168.1.166:631/ipp/print` (TLS auto-signé TOFU) : **OK** ✅
  - `Validate-Job` accepté par la HP ENVY 5000 pour : **`image/pwg-raster` ✅**, **`image/urf` ✅**, **`application/PCLm` ✅**.

---

## 2. Matrice des marques d'imprimantes courantes en France

| Marque | Gammes courantes | Protocoles typiques | Stratégie DadPrinter |
| :--- | :--- | :--- | :--- |
| **HP** | DeskJet, ENVY, OfficeJet, Smart Tank, LaserJet | IPP/IPPS + `PWG Raster`, `URF`, `PCLm` (PDF rare sur entrée de gamme) | PWG Raster / URF / PCLm + TLS TOFU + gestion verso `rotated` |
| **Canon** | PIXMA, MAXIFY, i-SENSYS | IPP/IPPS + `URF`, `PWG Raster`, parfois `PDF` | PWG Raster / URF + A4 par défaut |
| **Epson** | EcoTank, Expression Home, WorkForce | IPP/IPPS + `URF`, `PWG Raster`, `JPEG` | PWG Raster / URF |
| **Brother** | DCP, MFC, HL | IPP/IPPS + `PWG Raster`, `URF`, `PDF` (laser) | PWG Raster / URF / PDF |
| **Samsung** | Xpress / SL-M20xx (repris par HP) | IPP + `PWG Raster` / `URF` / `PDF` | PWG Raster / URF / PDF |
| **Xerox / Lexmark / Kyocera** | Laser maison & bureau | IPP/IPPS + `PDF`, `PWG Raster` | PDF ou PWG Raster (raster N&B garanti) |

---

## 3. Matrice des surcouches Android (Focus Redmi / MIUI / HyperOS)

| Surcouche / Constructeur | Particularités connues | Contre-mesures intégrées dans DadPrinter |
| :--- | :--- | :--- |
| **Xiaomi / Redmi / POCO (MIUI & HyperOS)** | • Feuille de partage modifiée pouvant masquer Direct Share<br>• Arrêt agressif des services en arrière-plan<br>• Menu *Impression* caché dans *Plus de connectivité*<br>• Raccourcis épinglés bloqués par défaut<br>• Apps MIUI (Mi Browser, Fichiers) envoyant parfois `*/*` ou URIs temporaires | • Double exposition : **Sharing Shortcuts** + **2 `<activity-alias>`**<br>• `ForegroundService` (`shortService`) avec notification active<br>• Bouton direct `ACTION_PRINT_SETTINGS` + aide MIUI dans Paramètres<br>• Widget Glance (au lieu de dépendre des raccourcis épinglés)<br>• Copie immédiate de l'URI dans le cache + détection par *magic bytes* |
| **Samsung (One UI)** | • Direct Share très bien supporté (possibilité d'épingler dans la feuille de partage)<br>• Parfois optimisation batterie en veille profonde | • Sharing Shortcuts + `reportShortcutUsed()`<br>• `ForegroundService` |
| **Oppo / OnePlus / Realme (ColorOS / OxygenOS)** | • Gestion batterie stricte en arrière-plan | • `ForegroundService` + retry réseau doux |
| **Google Pixel / Motorola / Stock Android** | • Comportement de référence Android 8 → 16 | • Support complet de toutes les intégrations |
