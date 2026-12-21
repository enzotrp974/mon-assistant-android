# PRD — Mon Assistant (Android Samsung)

## 1. Vision & Problème
Un père qui ne sait pas écrire (et lit sommairement) utilise un smartphone Samsung au quotidien pour répondre à des e-mails professionnels (chantiers, commandes, régies, clients en Suisse), des messages WhatsApp, des SMS et faire des recherches web.

La dictée vocale du clavier Google échoue pour lui car :
- elle n'a aucun contexte (message reçu, destinataire, brouillon déjà commencé en plusieurs fois) ;
- elle fait des fautes d'orthographe, de grammaire, de ponctuation et de mise en page qu'il ne peut pas repérer ni corriger ;
- elle n'ajoute pas les formules de politesse adaptées ni ne vérifie les noms propres ou adresses (ex. *Immeuble Henry-Moussard*).

**Mon Assistant** est une application Android 100 % privée, pensée comme une surprise clé en main, qui transforme sa voix (français et portugais libre) en messages impeccables, relus à voix haute avec suivi mot par mot, et collés automatiquement dans le champ actif sans jamais envoyer tout seul.

---

## 2. Utilisateurs & Parcours

### A. Enzo (installateur & testeur)
1. Teste l'APK sur son propre Samsung (S26 Ultra).
2. Au tout premier lancement, un assistant **« Mise en route Enzo »** (1 minute) guide :
   - la saisie de la clé API Gemini (**bouton Coller** en 1 appui, **scanner un QR code**, et **Tester la clé** qui vérifie l'accès et sélectionne automatiquement les modèles disponibles) ;
   - les autorisations Samsung guidées étape par étape : Microphone, Contacts, Bulle au-dessus des applis, Service d'accessibilité, Notifications, et **Batterie « Non restreinte »** (critique sur Samsung One UI).
3. Appuie sur **« Prêt pour mon père »** → l'écran de mise en route disparaît et laisse place à l'accueil surprise.
4. Accède à tout moment au **menu Réglages caché** par appui long (2 s) sur le titre **« Mon Assistant »** (clé API, modèles, voix, gestion de la mémoire perso, historique récent, diagnostic permissions).

### B. Papa (utilisateur quotidien)
1. **Accueil surprise (1re ouverture)** : accueil vocal chaleureux et patient (tutoiement), rappelle qu'il peut parler en portugais s'il cherche ses mots et que l'app rédigera en français parfait, et demande en 1–2 questions très simples son prénom / sa signature.
2. **Bulle flottante discrète au-dessus du clavier** :
   - N'apparaît **uniquement** quand le clavier est ouvert.
   - Automatiquement masquée et mise en pause sur les applis sensibles (banques suisses/internationales, gestionnaires de mots de passe, champs mot de passe).
   - Semi-transparente, bien visible, déplaçable au doigt.
   - **Appui simple (< 0,75 s) — Mode Express sur place** : ouvre une petite barre micro juste au-dessus du clavier sans quitter l'app (idéal pour une recherche Google/Maps ou une réponse très courte), corrige/améliore la phrase et la colle directement dans le champ actif (avec bouton **✕ Annuler** pendant l'écoute et **↩ Annuler le collage** pendant 5 s).
   - **Maintien 0,75 s (anneau de progression + légère vibration) — Mode Complet plein écran** : capture le contexte ambiant (texte vu juste avant l'ouverture du clavier + écran actuel + brouillon déjà saisi + notifications récentes) et ouvre l'app en plein écran.
3. **Icône classique sur l'écran d'accueil** : ouvre le mode complet plein écran pour rédiger un message de zéro (avec boutons **Copier** et **Partager vers WhatsApp / Mail / SMS**).
4. **Conversation vocale naturelle (Mode Complet)** :
   - Audio média normal du téléphone (`USAGE_MEDIA`, jamais mode appel téléphonique).
   - **Haut-parleur / Son activé par défaut** + **gros bouton « Couper le son »** bien visible : en mode muet, l'utilisateur parle toujours, l'assistant reste totalement silencieux et affiche ses textes en très gros (sauf appui sur **« Lire à voix haute »**).
   - **Gros bouton Pause / Micro** pour les environnements bruyants (voiture, chantier).
   - **Français & Portugais libres** : répond à l'oral dans la langue parlée ; rédige dans la langue du destinataire vu à l'écran (français par défaut, portugais sur demande ou si le correspondant écrit en portugais).
   - **Questions ciblées uniquement si nécessaire** : direct au but sur un message simple ; 1–2 questions très simples + **vérification Google Search en direct** dès qu'il y a une adresse, un immeuble, une entreprise, un nom propre, une date, un montant ou un doute.
   - **Contexte ambiant sans sur-interprétation** : l'IA sait que le texte capturé à l'écran peut ne pas être lié à la demande et ne l'utilise que s'il correspond.
   - **Fusion des mails commencés en plusieurs fois** : si un début de brouillon existe déjà dans le champ, l'IA le reprend et fusionne le tout en un message propre (salutation, paragraphes, ponctuation, formule de politesse et signature).
   - **Objet sur les nouveaux mails** : si l'utilisateur démarre un nouveau mail dont l'Objet est vide, l'IA génère un Objet court et pro.
5. **Relecture géante avec suivi mot par mot (Karaoké)** :
   - Affichage en très gros caractères (`26–30sp`), fort contraste, mise en page aérée.
   - Lecture vocale synchronisée **mot par mot** (surlignage dynamique en direct) : démarre automatiquement quand le son est activé, ou sur appui du bouton **« Lire à voix haute »** en mode muet.
   - Après lecture, l'assistant propose de modifier à la voix (« rajoute que je passe mardi », « plus poli », « en portugais ») sans tout recommencer.
   - Gros bouton vert **« C'est bon · Coller »** (retourne dans l'app cible et remplit le champ texte + l'Objet si vide, **sans jamais cliquer sur Envoyer**), bouton **« Copier »** et bouton **« Lire à voix haute »**.
   - **Historique récent (10 derniers brouillons)** stocké localement pour ne jamais perdre un texte en cas de fermeture accidentelle.
6. **Mémoire locale & Contacts** :
   - Recherche locale à la demande dans les **Contacts** du téléphone (orthographe exacte des noms, entreprises) sans jamais envoyer tout le répertoire.
   - Mémorisation locale automatique des lieux, chantiers, adresses et contacts vérifiés (ex. *Immeuble Henry-Moussard*) pour les réutiliser les fois suivantes.

---

## 3. Contraintes techniques & Sécurité
- **Cible** : Android 9+ (`minSdk = 28`), optimisé Samsung One UI (`compileSdk = 36`, `targetSdk = 36`).
- **Dépôt GitHub public** : **ZÉRO secret** dans le code source, les commits ou les logs. Clé API Gemini stockée uniquement dans `EncryptedSharedPreferences` sur l'appareil (et jamais loggée).
- **Batterie** : `AccessibilityService` 100 % événementiel avec limitation de fréquence (throttle 600 ms), zéro polling, zéro capture d'écran en veille, tampon RAM volatil (TTL 15 s) purgé immédiatement sur écrans sensibles.
- **Résilience IA** :
  - Principal : **Gemini Live API** (`BidiGenerateContent` WebSocket, PCM 16 kHz / 24 kHz, `googleSearch` + outils `propose_draft`, `search_contacts`, `save_memory`).
  - Repli automatique + Mode Express : **Gemini REST `generateContent`** avec audio inline + `googleSearch`, garantissant que l'app fonctionne même si la session Live WebSocket coupe.
  - Hors-ligne / réseau faible : message clair sans perdre le brouillon en cours.

---

## 4. Critères d'acceptation
1. Compilation propre `./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug` avec 0 erreur.
2. Vérification réelle sur émulateur Android (installation APK, parcours setup Enzo, onboarding surprise, mode conversation, relecture karaoké, réglages cachés, captures d'écran réelles vérifiées).
3. Audit et amélioration UI/Design par Claude Opus 5.5 sur captures réelles.
4. Validation finale par Council multi-fournisseurs (Opus + Neon + Astra) sur le SHA final figé.
