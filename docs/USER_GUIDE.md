# Guide d'utilisation & Installation — DadPrinter

Ce guide explique comment installer **DadPrinter** sur un téléphone Android (notamment **Xiaomi / Redmi sous MIUI ou HyperOS**) et comment s'en servir au quotidien.

---

## 1. Installation initiale (à faire une seule fois)

1. Transférez le fichier **`DadPrinter-v1.0.0-release.apk`** (2,4 Mo, version release signée) sur le téléphone (câble USB, transfert local ou clé USB) puis touchez-le pour l'installer.
   - *Sous Redmi / MIUI / HyperOS, Android peut demander d'autoriser « Installer des applis inconnues » depuis votre gestionnaire de fichiers — c'est normal pour un APK hors Play Store.*
   - *Comme il s'agit d'une vraie version release signée avec un keystore persistant, toutes les futures mises à jour de DadPrinter s'installeront directement par-dessus sans jamais perdre l'imprimante ni les réglages.*
2. Vérifiez que le téléphone et l'imprimante (ex. **HP ENVY 5000**) sont connectés au **même réseau Wi-Fi**.
3. Ouvrez **DadPrinter** : l'application recherche automatiquement les imprimantes sur le réseau (2 à 10 secondes).
   - Si elle n'apparaît pas (box ou répéteur bloquant le multicast), appuyez sur **« Imprimante introuvable ? Ajouter par adresse IP »** et saisissez l'IP (ex. `192.168.1.42`).
4. Touchez le nom de votre imprimante :
   - Les 2 contacts de partage (**Imprimer N&B** et **Imprimer Couleur**) sont créés automatiquement.
   - Appuyez sur **« Imprimer une page de test »** pour vérifier que tout sort bien en A4.
5. **Activer le menu « Imprimer » d'Android** :
   - Appuyez sur **« Ouvrir les paramètres d'impression »** → activez l'interrupteur **DadPrinter**.
   - *(Sous Redmi MIUI / HyperOS, ce menu se trouve sinon dans Paramètres → Connexion et partage → Impression → DadPrinter.)*

---

## 2. Comment imprimer au quotidien

### Méthode 1 — Partager comme à un contact (la plus rapide)
1. Ouvrez un **PDF**, une **photo**, un document **Word (.docx ou ancien .doc)**, **Excel (.xlsx ou .xls)**, **PowerPoint (.pptx ou .ppt)**, **LibreOffice (.odt)**, **HTML**, **RTF** ou **Texte** (depuis WhatsApp, Gmail, Chrome, Fichiers…).
   - Les anciens fichiers Office sont imprimés avec leur texte, leurs titres et leurs tableaux (la mise en forme fine — polices, couleurs — n'est pas reproduite). Un document protégé par mot de passe doit d'abord être enregistré en PDF.
2. Appuyez sur **Partager**.
3. Choisissez :
   - 🖨️ **Imprimer N&B** (icône noire — force le vrai Noir & Blanc, zéro encre couleur gaspillée)
   - 🖨️ **Imprimer Couleur** (icône bleue colorée)
4. Selon le réglage choisi dans *Paramètres* :
   - **Mode aperçu (par défaut)** : vérifiez la miniature et le nombre de copies, puis appuyez sur le gros bouton vert **IMPRIMER**.
   - **Mode 1-clic immédiat** : l'impression démarre automatiquement après un compte à rebours de **3 secondes** (avec bouton **Annuler / Modifier**).

### Méthode 2 — Depuis le menu « Imprimer » d'Android
Dans Chrome, Gmail, Galerie ou un lecteur PDF → menu `⋮` → **Imprimer** → sélectionnez votre imprimante DadPrinter (format A4 déjà réglé par défaut).

### Méthode 3 — Depuis l'application, le Widget ou le volet rapide
- **Écran principal DadPrinter** : gros bouton bleu **Imprimer un document** ou gros bouton vert **Imprimer une photo**.
- **Widget sur l'écran d'accueil** : appui long sur le fond d'écran → *Widgets* → ajoutez **DadPrinter — Accès rapide**.
- **Volet Paramètres Rapides** : tirez la barre du haut → *Modifier* → ajoutez la tuile **Imprimer**.

---

### Si l'imprimante change d'adresse IP
Après une coupure de courant, la box (Livebox, Freebox, Bbox…) peut donner une nouvelle adresse à l'imprimante. DadPrinter s'en rend compte tout seul : il affiche **« Recherche de l'imprimante sur le Wi-Fi… »** quelques secondes, la retrouve grâce à son identifiant unique (jamais l'imprimante d'un voisin, même du même modèle) et enregistre la nouvelle adresse. Rien à refaire.

### Si l'imprimante est « occupée » ou « bloquée »
- **« Imprimante occupée »** : elle termine un autre document. À l'impression, DadPrinter attend tout seul qu'elle soit libre (jusqu'à environ une minute).
- **« Imprimante bloquée »** : un ancien document (souvent un envoi interrompu) est resté coincé dans l'imprimante, qui refuse alors tout le reste. Appuyez sur le bouton rouge **Débloquer l'imprimante**.
- Si ça ne suffit pas : **éteignez l'imprimante** avec son bouton ⏻, attendez 10 secondes, rallumez-la, puis appuyez sur **Actualiser** (↻). Redémarrer le téléphone ne sert à rien : le document coincé est dans l'imprimante.
- **« Impression à vérifier »** : le document est parti, mais l'imprimante n'a pas confirmé l'avoir reçu (connexion lente, par exemple à distance par VPN). Regardez s'il est sorti **avant** d'appuyer sur **Réessayer**, pour ne pas l'imprimer deux fois.

---

## 3. Conseils spécifiques Xiaomi / Redmi (MIUI & HyperOS)

- **Boutons de partage** : même si MIUI replie la rangée des contacts Direct Share, les deux icônes **Imprimer N&B** et **Imprimer Couleur** restent toujours disponibles dans la liste principale des applications de partage.
- **Économie de batterie** : si un document très long s'interrompt quand l'écran se verrouille, ouvrez **DadPrinter → Paramètres ⚙️ → Réglages batterie de DadPrinter** et choisissez **« Pas de restriction »**.
