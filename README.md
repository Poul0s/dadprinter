<img src="assets/icon.svg" width="64" height="64" alt="">

# DadPrinter

Application Android d'impression **ultra-simple, sans publicité, sans abonnement et 100 % locale**, conçue pour permettre à n'importe qui (y compris des personnes peu à l'aise avec l'informatique) d'imprimer facilement sur des imprimantes Wi-Fi (HP, Canon, Epson, Brother, Samsung, etc.).

## Fonctionnalités clés

- **Partage façon « Contact »** : deux cibles directes **Imprimer — Noir & Blanc** et **Imprimer — Couleur** (Direct Share + double `activity-alias` garanti sur Redmi/MIUI/HyperOS).
- **Menu « Imprimer » natif Android** (`PrintService`) depuis Chrome, Gmail, PDF, Galerie, etc.
- **Accès partout** : écran d'accueil ultra-simple, *Ouvrir avec*, Widget écran d'accueil, Tuile Paramètres Rapides.
- **Multi-formats** : PDF, Photos/Images (JPEG, PNG, WebP, HEIC…), Word (`.docx` et ancien `.doc`), Excel (`.xlsx` et ancien `.xls`), PowerPoint (`.pptx` et ancien `.ppt`), LibreOffice (`.odt`), `.rtf`, `.html`, `.txt`, `.csv`, `.md`.
- **Imprimante retrouvée automatiquement** si la box lui donne une nouvelle adresse IP (identifiant unique `printer-uuid`, recherche Wi-Fi mDNS + réseau local).
- **Imprimante bloquée par un ancien document** détectée (« Imprimante bloquée » + bouton *Débloquer*, sinon conseil clair) ; attente automatique quand elle termine un autre document ; téléphone et Wi-Fi gardés éveillés pendant l'envoi ; un document n'est jamais envoyé deux fois (si l'imprimante tarde à répondre, DadPrinter vérifie dans sa file qu'elle l'a bien reçu).
- **Compatibilité imprimantes HP & grand public** : IPP/IPPS avec encodage natif **PWG Raster**, **URF (AirPrint)**, **PCLm** et **PDF**, format **A4 par défaut** et gestion automatique du recto-verso.
- **Choix du mode au partage** : confirmation sécurisée (aperçu + copies + bouton IMPRIMER) **ou** impression immédiate 1-clic (avec annulation 3 s), réglable par un interrupteur dans les Paramètres.

## Documentation

- [Guide d'installation & utilisation](docs/USER_GUIDE.md)
- [Spécifications fonctionnelles & techniques](docs/SPECS.md)
- [Architecture technique](docs/ARCHITECTURE.md)
- [Compatibilité Imprimantes & Android (MIUI/HyperOS)](docs/COMPATIBILITY.md)
- [Journal d'avancement](docs/PROGRESS.md)

## Compilation (Android SDK 35+, JDK 17)

```bash
export ANDROID_HOME=/home/paul/Android/Sdk
./gradlew :printing-core:test --no-daemon --max-workers=1
./gradlew :app:assembleRelease --no-daemon --max-workers=1
```

> La signature release lit `keystore.properties` à la racine du projet (ou les variables d'environnement `DADPRINTER_KEYSTORE_PATH`, `DADPRINTER_KEYSTORE_PASSWORD`, `DADPRINTER_KEY_ALIAS`, `DADPRINTER_KEY_PASSWORD`). Les fichiers `keystore/` et `keystore.properties` sont ignorés par Git.
