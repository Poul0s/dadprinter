<div align="center">

<img src="assets/icon.svg" width="96" height="96" alt="DadPrinter icon">

# DadPrinter

**Printing on Android made as simple as sending a message to a contact.**

*Dead simple · Ad-free · No account · 100% local Wi-Fi*

![Version](https://img.shields.io/badge/version-1.1.2-1D4ED8?style=flat-square)
![Android](https://img.shields.io/badge/Android-8.0%2B%20(API%2026%2B)-3DDC84?style=flat-square&logo=android&logoColor=white)
![Kotlin](https://img.shields.io/badge/Kotlin-Jetpack%20Compose-7F52FF?style=flat-square&logo=kotlin&logoColor=white)
![Protocols](https://img.shields.io/badge/IPP%20%2F%20IPPS-PWG%20%C2%B7%20URF%20%C2%B7%20PCLm%20%C2%B7%20PDF-0F766E?style=flat-square)
![APK](https://img.shields.io/badge/Release%20APK-~2.4%20MB-334155?style=flat-square)
[![License: MIT](https://img.shields.io/badge/License-MIT-F59E0B?style=flat-square)](LICENSE)

[Download APK (GitHub)](https://github.com/Poul0s/dadprinter/releases/latest) · [Download APK (Forgejo)](https://git.psalame.fr/psalame/dadprinter/releases) · [Architecture](docs/ARCHITECTURE.md) · [Compatibility](docs/COMPATIBILITY.md) · [License](LICENSE)

</div>

---

## Why DadPrinter?

Printing a PDF from WhatsApp, a photo, or a Word document on Android is still far too painful: bloated OEM apps with forced accounts, ads, buried menus, US Letter defaults on European printers, and silent failures with cryptic messages.

**DadPrinter** fixes that:
- **Built for everyone** (parents, seniors, everyday users): large high-contrast buttons (tested with 145%+ font scaling), zero network jargon, and clear actionable messages *(app UI is currently in French)*.
- **Zero cloud, zero ads, zero tracking**: no location permission, no broad storage access — everything stays on your local Wi-Fi network.
- **Broad Wi-Fi printer support**: HP (ENVY, DeskJet, OfficeJet, Smart Tank, LaserJet), Canon (PIXMA, MAXIFY, i-SENSYS), Epson (EcoTank, WorkForce), Brother, Samsung, Xerox, Lexmark, Kyocera, and other IPP/AirPrint/Mopria printers.

---

## Screenshots

<table>
  <tr>
    <td align="center" width="25%">
      <img src="assets/screenshots/home.png" width="210" alt="DadPrinter Home Screen">
      <br>
      <sub><b>Home Screen</b><br>Live printer status, oversized buttons &amp; print history</sub>
    </td>
    <td align="center" width="25%">
      <img src="assets/screenshots/print-confirm.png" width="210" alt="DadPrinter Print Confirmation Sheet">
      <br>
      <sub><b>Share &amp; Print Preview</b><br>Page preview, B&amp;W / Color, copies &amp; duplex</sub>
    </td>
    <td align="center" width="25%">
      <img src="assets/screenshots/setup-ready.png" width="210" alt="DadPrinter Guided Printer Setup">
      <br>
      <sub><b>Guided Setup</b><br>Test page &amp; Android Print Service shortcut</sub>
    </td>
    <td align="center" width="25%">
      <img src="assets/screenshots/settings.png" width="210" alt="DadPrinter Settings">
      <br>
      <sub><b>Settings</b><br>1-click share toggle, duplex default &amp; printer tools</sub>
    </td>
  </tr>
</table>

---

## Download & Install

Grab the signed release APK (~2.4 MB) directly from the Releases page:

- **GitHub Releases**: https://github.com/Poul0s/dadprinter/releases/latest
- **Forgejo Releases**: https://git.psalame.fr/psalame/dadprinter/releases

1. Download `DadPrinter-v1.1.2-release.apk` on your Android 8.0+ phone and install it *(allow "Install unknown apps" if prompted)*.
2. Connect your phone and printer to the **same Wi-Fi network**, then open **DadPrinter** — it discovers printers automatically (with manual IP entry as a fallback).
3. Tap your printer, print a test page, and optionally enable **DadPrinter** in Android's *Print Services* settings.

---

## Print from Anywhere (7 Entry Points)

Once your printer is set up, DadPrinter is accessible everywhere across Android:

| Entry Point | How it works |
| :--- | :--- |
| **Contact-style Direct Share** | Two dedicated share targets — **Print B&W** and **Print Color** — right inside the Android share sheet (WhatsApp, Gmail, Files, Gallery…). |
| **Dual fallback icons (MIUI / HyperOS)** | Two `<activity-alias>` entries guarantee both **B&W** and **Color** print buttons appear even on Xiaomi / Redmi / POCO devices that hide Direct Share. |
| **Native Android Print menu** | Full `PrintService` integration for Chrome, Gmail, PDF viewers, and Gallery with **A4 set as default**. |
| **Main App Home Screen** | At-a-glance printer status, **Test Page**, two oversized buttons (*Print Document* / *Print Photo*), and recent print history. |
| **Open with DadPrinter** | Open PDFs, images, and Office files straight from *Downloads* or any file manager (`ACTION_VIEW`). |
| **Home Screen Widget** | Jetpack Glance widget for one-tap printing right from the home screen. |
| **Quick Settings Tile** | Launch printing directly from the Android notification shade (`TileService`). |

### Two Share Modes (Switchable in Settings)

- **Safe Confirmation Mode *(default)***: shows a first-page preview, page count, B&W / Color toggle, copy counter, duplex toggle, and a large **PRINT** button.
- **Instant 1-Click Mode**: starts printing immediately after tapping the share target, with a visible **3-second countdown** and a large **Cancel** button.

---

## Supported Formats

DadPrinter detects files by inspecting **magic bytes** and internal archive structure (essential when WhatsApp or MIUI shares files as `*/*` or `application/octet-stream`). All Office parsers are written in **pure Kotlin** with zero heavy dependencies (~2.4 MB final APK).

| Category | Extensions | Rendering Details |
| :--- | :--- | :--- |
| **PDF** | `.pdf` | Native `PdfRenderer` at 300 DPI (or direct PDF passthrough when preferred) |
| **Photos & Images** | `.jpg`, `.jpeg`, `.png`, `.webp`, `.gif`, `.bmp`, `.heic` | Automatic EXIF orientation, clean A4 fitting (1 photo per page on multi-share) |
| **Microsoft Word** | `.docx`, `.doc` *(97–2003)* | Headings, styles, lists, tables, page breaks, embedded images (`.docx`) |
| **Microsoft Excel** | `.xlsx`, `.xls` *(BIFF8)* | Visible sheets, cached formula results, locale-friendly dates, percentages & currency |
| **PowerPoint** | `.pptx`, `.ppt` *(97–2003)* | One page per slide: titles, bullets, text boxes, tables, images (`.pptx`) |
| **LibreOffice** | `.odt` | Headings, styles, lists, tables, embedded images |
| **Text & Web** | `.rtf`, `.html`, `.htm`, `.md`, `.csv`, `.txt` | Formatted RTF/HTML, CSV tables, Markdown headings/lists, plain text |

---

## Real-World Reliability & Printer Engine

- **IPP 1.1/2.0 & IPPS (TLS TOFU)**: Trust-On-First-Use certificate fingerprint pinning for the self-signed TLS certificates used by home printers.
- **Automatic format negotiation & streaming low-memory encoders**:
  - **`image/pwg-raster`** (Mopria / IPP Everywhere) — true `sgray_8` monochrome (zero color ink wasted) or `srgb_8`, PackBits compression
  - **`image/urf`** (Apple AirPrint UNIRAST)
  - **`application/PCLm`** (HP / Mopria, lossless Flate strips for crisp text)
  - **`application/pdf`** & **`image/jpeg`**
  - **A4 default** (`iso_a4_210x297mm`) and CUPS-compliant **duplex back-side transforms** (`rotated`, `flipped`, `manual-tumble`).
- **Automatic printer relocation on IP change**: tracks each printer's `printer-uuid` and automatically rediscovers it via mDNS + local subnet scan when DHCP assigns a new IP — never confusing it with another printer of the same model.
- **Stuck & busy printer handling**: detects stale processing jobs blocking the printer queue, offers a **Unblock Printer** action (or clear power-cycle guidance when the firmware refuses cancellation), and automatically waits when the printer is busy finishing another job.
- **No duplicate prints**: keeps CPU and Wi-Fi awake during upload (`WAKE_LOCK` + `WifiLock`), cancels partial jobs if an upload is interrupted, and queries the printer's job queue/history (`Get-Jobs`) if a `Print-Job` response times out — never blindly sending the same document twice.

---

## Architecture

The repository is split into **two Gradle modules** so the entire IPP client, raster encoders, and document parsers stay Android-free and fast to unit-test on the JVM:

```mermaid
flowchart LR
    A["Entry Point<br/>Share · PrintService · App · Widget · Tile"] --> B["Magic-Byte Detection<br/>& Local Cache Copy"]
    B -->|PDF| D["PdfRenderer<br/>(A4 · 300 DPI)"]
    B -->|Images| E["ImageDecoder + EXIF<br/>(A4 · 300 DPI)"]
    B -->|DOCX/DOC · XLSX/XLS<br/>PPTX/PPT · ODT · RTF/HTML/TXT| C["Pure Kotlin Parsers<br/>(:printing-core)"]
    C --> F["RichDocumentPdfRenderer<br/>(Vector A4 PDF)"]
    F --> D
    D --> G{"FormatNegotiator"}
    E --> G
    G -->|PWG / URF / PCLm / PDF| H["Streaming Encoders<br/>+ Duplex Flip"]
    H --> I["IppPrinterClient<br/>(IPP / IPPS · TOFU)"]
    I --> J["Wi-Fi Printer"]
```

```text
dadprinter/
├── printing-core/   # Pure Kotlin JVM library: IPP/IPPS client, PWG/URF/PCLm encoders, Office parsers, mock IPP tests
├── app/             # Android app (Jetpack Compose, Material 3, PrintService, Direct Share, Glance Widget, Quick Tile)
└── docs/            # User guide, specs, architecture, compatibility matrix & changelog (French)
```

---

## Building & Testing

### Requirements
- **JDK 17**
- **Android SDK 35+** (`ANDROID_HOME` or `sdk.dir` in `local.properties`)

### Commands

```bash
# Run unit & mock IPP server tests (pure JVM, no emulator needed)
./gradlew :printing-core:test --no-daemon

# Build Debug APK
./gradlew :app:assembleDebug --no-daemon

# Build Release APK (R8 minified, ~2.4 MB)
./gradlew :app:assembleRelease --no-daemon
```

> **Release Signing**: `assembleRelease` reads `keystore.properties` at the project root (`storeFile`, `storePassword`, `keyAlias`, `keyPassword`) or the environment variables `DADPRINTER_KEYSTORE_PATH`, `DADPRINTER_KEYSTORE_PASSWORD`, `DADPRINTER_KEY_ALIAS`, and `DADPRINTER_KEY_PASSWORD`. `keystore/`, `releases/`, and `keystore.properties` are gitignored.

---

## Documentation *(FR)*

- [User & Installation Guide (FR)](docs/USER_GUIDE.md) *(including Xiaomi / Redmi MIUI & HyperOS tips)*
- [Functional & Technical Specifications (FR)](docs/SPECS.md)
- [Technical Architecture (FR)](docs/ARCHITECTURE.md)
- [Printer & Android Compatibility Matrix (FR)](docs/COMPATIBILITY.md)
- [Progress & Changelog (FR)](docs/PROGRESS.md)

---

## License

This project is licensed under the **[MIT License](LICENSE)** — you are free to use, modify, distribute, and resell it for both personal and commercial purposes, provided the original copyright and license notice are included.
