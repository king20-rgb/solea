# Soléa – lecteur IPTV pour Fire TV Stick et box Android

Interface pensée pour la télécommande, dans l'esprit d'IPTV Smarters, avec sa propre direction artistique « Calanque » (couleurs de Marseille) :
bleu nuit, orange coucher de soleil, turquoise, police Outfit.

## Écrans
- **Connexion** : Xtream Codes (nom de la playlist, utilisateur, mot de passe, URL du serveur) ou lien M3U, ou « chaînes gratuites » pour tester
- **Accueil** : grandes tuiles TV en direct / Films / Séries, « Reprendre » (dernier film ou épisode), dernière chaîne, Guide TV, Favoris, Rechercher, Mon compte, date d'expiration de l'abonnement
- **TV en direct** : catégories, liste des chaînes avec logo et programme en cours, aperçu vidéo + guide TV à droite
- **Films / Séries** : catégories + grille d'affiches avec note et barre de progression
- **Fiche** : image de fond, résumé, durée, genre, Lecture / Reprendre / Depuis le début / Favori ; pour les séries, saisons et épisodes
- **Lecteur** : bandeau d'infos (programme, progression, heure de fin), zapping

## Fonctions
- Plusieurs playlists / comptes enregistrés (⚙ › Mes playlists)
- Guide TV automatique (Xtream) ou lien XMLTV au choix
- Favoris, récents, recherche globale (chaînes + films + séries)
- Reprise de lecture des films et épisodes là où tu t'es arrêté, épisode suivant proposé
- Langue audio, sous-titres, qualité vidéo, format d'image (original / plein écran)
- Minuteur de veille (15 min à 2 h)
- Contrôle parental : code PIN, catégories adultes verrouillées d'office
- Chaîne au démarrage, reconnexion automatique si un flux coupe

## Télécommande
- **OK** : ouvrir · une 1re fois sur une chaîne = aperçu, une 2e fois = plein écran
- **Appui long sur OK** : ajouter / retirer des favoris
- **Retour** : écran précédent
- **Menu (☰)** : réglages, ou pendant la lecture : audio, sous-titres, qualité, format, minuteur
- Lecture d'une chaîne : **▲▼** zapper, **◀** liste, **▶** infos
- Lecture d'un film : **◀ ▶** −10 s / +10 s, **⏪ ⏩** −30 s / +30 s, **OK** ou **⏯** pause

## Obtenir l'APK
1. **Le plus simple** : autoriser dans claude.ai (Réglages › Capacités) les domaines `dl.google.com`, `maven.google.com`,
   `repo.maven.apache.org`, `services.gradle.org`, `plugins.gradle.org` : Claude compile et envoie l'APK.
2. **GitHub** : envoyer ce dossier dans un dépôt public ; l'onglet Actions compile l'APK (≈ 5 min). Lien fixe :
   `https://github.com/TON-PSEUDO/TON-DEPOT/releases/latest/download/IPTV-Player.apk`
3. **Android Studio** sur Mac : ouvrir le dossier, puis Build › Build APK(s).

## Installer sur le Fire TV Stick
1. Paramètres › Ma Fire TV › Options pour les développeurs › **Applications de sources inconnues** : activer pour « Downloader ».
   (Menu absent : Paramètres › Ma Fire TV › À propos › cliquer 7 fois sur le nom de l'appareil.)
2. Installer **Downloader** depuis l'Amazon Appstore, y taper le lien de l'APK, puis Installer.

Soléa ne fournit aucun contenu : elle lit les playlists et comptes que tu lui donnes.
