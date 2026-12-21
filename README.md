# Mon Assistant (Android)

Application Android vocale pensée pour aider un proche qui ne sait pas écrire (et lit sommairement) à rédiger des messages, e-mails et recherches web impeccables en français et en portugais sur smartphone Samsung.

## Fonctionnalités clés

- **Bulle flottante discrète (clavier ouvert uniquement)** : apparaît uniquement au-dessus du clavier, masquée automatiquement sur les applis bancaires et mots de passe.
  - **Appui simple** : mode Express sur place (recherche web, courte réponse) avec annulation rapide.
  - **Maintien 0,75 s** : ouvre l'assistant en plein écran avec le contexte ambiant du message à l'écran.
- **Conversation vocale naturelle FR / PT (Gemini Live API)** : audio média normal du téléphone, bouton **Couper le son** (mode muet strict), bouton **Pause / Micro** pour les endroits bruyants, et vérification internet en direct (adresses, noms propres, entreprises).
- **Relecture géante avec suivi mot par mot (Karaoké)** : texte en très gros caractères, lecture vocale synchronisée mot par mot, retouches libres à la voix, fusion des mails commencés en plusieurs fois et génération d'Objet sur les nouveaux mails.
- **Collage sécurisé, jamais d'envoi automatique** : insère le message propre dans Gmail, Samsung Mail, WhatsApp, SMS ou navigateur, mais laisse toujours l'utilisateur appuyer sur Envoyer.
- **Effet surprise & mémoire locale** : mise en route guidée en 1 minute pour l'installateur (clé API Gemini par QR code ou collage en 1 appui, autorisations Samsung et batterie non restreinte), puis accueil vocal chaleureux pour l'utilisateur final.

## Sécurité & Vie privée

- **Zéro secret dans ce dépôt** : aucune clé API n'est stockée dans le code source. La clé Gemini est saisie dans l'app et chiffrée localement via Android Keystore (`EncryptedSharedPreferences`).
- **Écrans sensibles ignorés** : les applications bancaires, gestionnaires de mots de passe et champs mot de passe désactivent automatiquement la bulle et la lecture de contexte.
- **Contacts et mémoire 100 % locaux** : le répertoire n'est jamais envoyé en bloc ; seule une recherche ciblée locale répond à une demande précise.

## Compiler l'APK

```bash
./gradlew :app:assembleDebug
```

L'APK généré se trouve dans `app/build/outputs/apk/debug/app-debug.apk`.
La clé API Gemini se configure uniquement dans l'application (collage en 1 appui ou scan QR code) et reste stockée exclusivement dans le coffre chiffré Android Keystore de l'appareil.

## Documentation

- [PRD complet](docs/PRD.md)
- [Plan des tickets](docs/TICKETS.md)
