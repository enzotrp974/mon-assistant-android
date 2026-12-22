# Mon Assistant (Android)

Application Android vocale pensée pour aider un proche qui ne sait pas écrire (et lit sommairement) à rédiger des messages, e-mails et recherches web impeccables en français et en portugais sur smartphone Samsung.

## Fonctionnalités clés

- **Bulle flottante discrète (clavier ouvert uniquement)** : apparaît uniquement au-dessus du clavier, masquée automatiquement sur les applis bancaires et mots de passe.
  - **Appui simple** : mode Express sur place (recherche web, courte réponse) avec annulation rapide.
  - **Maintien 0,75 s** : ouvre l'assistant en plein écran avec le contexte ambiant du message à l'écran.
- **Conversation vocale naturelle FR / PT (Gemini Live API)** : audio média normal du téléphone, bouton **Couper le son** (mode muet strict), bouton **Pause / Micro** pour les endroits bruyants, résumé oral automatique en 1 phrase simple du message reçu, et vérification internet en direct (adresses, noms propres, entreprises).
- **On relit ensemble, sans les mains** : le texte est lu à voix haute, puis l'app demande « Tu veux changer quelque chose, ou c'est bon ? ». Il répond en parlant ; « c'est bon » colle le texte, sans jamais l'envoyer.
- **Noms de rues justes** : les rues et communes de Suisse romande sont reconnues à l'oreille, même mal prononcées et sans réseau (« Henri Moussart » → « Henri-Mussard »). En cas de doute, l'app demande au lieu de deviner.
- **Relecture géante avec suivi mot par mot (Karaoké)** : texte en très gros caractères, lecture vocale synchronisée mot par mot, **Toucher-pour-Lire** (appuyer sur n'importe quel mot relance la lecture à partir de ce mot exact), barre de progression discrète, **3 puces de retouche en 1 appui** (`Plus court`, `Plus poli`, `En portugais` / `En français`), retouches libres à la voix, fusion des mails commencés en plusieurs fois et génération d'Objet sur les nouveaux mails.
- **Auto-amélioratif en silence** : apprend automatiquement la signature, le ton par interlocuteur (vouvoiement pro / tutoiement amical) et les lieux/adresses récurrents à partir des messages validés, sans jamais demander de remplir un formulaire.
- **Zéro maintenance** : auto-réparation des modèles Gemini (basculer automatiquement si Google remplace un modèle, avec rafraîchissement silencieux hebdomadaire), détection douce si Samsung met la bulle ou l'accessibilité en pause, et vérificateur de mises à jour intégré dans les réglages cachés.
- **Collage sécurisé, jamais d'envoi automatique** : insère le message propre dans Gmail, Samsung Mail, WhatsApp, SMS ou navigateur, mais laisse toujours l'utilisateur appuyer sur Envoyer.
- **Effet surprise & mémoire locale** : mise en route guidée en 1 minute pour l'installateur (clé API Gemini par QR code ou collage en 1 appui, autorisations Samsung et batterie non restreinte), puis accueil 100 % vocal (zéro champ à taper) pour l'utilisateur final.

## Sécurité & Vie privée

- **Zéro secret dans ce dépôt** : aucune clé API n'est stockée dans le code source. La clé Gemini est saisie dans l'app et chiffrée localement via Android Keystore (`EncryptedSharedPreferences`).
- **Écrans sensibles ignorés** : les applications bancaires, gestionnaires de mots de passe et champs mot de passe désactivent automatiquement la bulle et la lecture de contexte.
- **Contacts et mémoire maîtrisés** : le répertoire n'est jamais envoyé en bloc (seule une recherche ciblée locale répond à une demande précise). La mémoire est stockée sur l'appareil ; seuls les rappels utiles sont envoyés à Gemini pendant la rédaction, et les codes 2FA, mots de passe et IBAN sont filtrés localement.

- **Adresses** : un lieu absent du répertoire embarqué est cherché dans l'annuaire officiel suisse en ligne, qui ne reçoit que le nom de ce lieu.

Source des noms de rues et de communes : répertoire officiel des rues, © swisstopo.

## Compiler l'APK

```bash
./gradlew :app:assembleDebug
```

L'APK généré se trouve dans `app/build/outputs/apk/debug/app-debug.apk`.
La clé API Gemini se configure uniquement dans l'application (collage en 1 appui ou scan QR code) et reste stockée exclusivement dans le coffre chiffré Android Keystore de l'appareil.

## Documentation

- [PRD complet](docs/PRD.md)
- [Plan des tickets](docs/TICKETS.md)
- [Décisions de la version 3](docs/V3.md)
