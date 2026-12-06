# Mesure d'usage anonyme (Aptabase)

Taipo envoie quelques événements d'usage à [Aptabase](https://aptabase.com) (serveur de l'UE, clé `A-EU-…` dans
`BuildConfig.APTABASE_APP_KEY`) avec le **SDK Kotlin d'Aptabase** (`com.github.aptabase:aptabase-kotlin:0.1.0`, via JitPack, dépôt
déclaré dans `settings.gradle.kts` et limité à son groupe). Le SDK est initialisé dans `TaipoApplication`, et `Analytics`
(`app/.../analytics/Analytics.kt`) est la seule porte d'entrée vers lui. Le catalogue et le filtrage des propriétés sont dans
`:core` (`fr.junade.taipo.analytics`) et testés en JVM. Le SDK s'occupe de l'envoi, de la session et du mode debug/release.

## Garanties

- **Aucun texte** : une propriété ne peut être qu'un nombre, un booléen ou un mot-clé court (`[a-z0-9_.-]`, 24 caractères au
  plus). `AnalyticsProps.of` écarte le reste (phrase, mot saisi, nom de fichier, majuscules, espaces) : même une erreur de
  code ne peut pas faire partir un texte.
- **Aucun identifiant** d'appareil ou de personne (les tranches `install_age` et `active_days` ci-dessous sont communes à tous les
  utilisateurs de même profil). La session Aptabase (gérée par le SDK) est anonyme et renouvelée après 1 h sans
  événement.
- **Champs de mot de passe** : `Analytics.sensitiveFieldActive` (tenu par `TaipoIme`) coupe tout événement tant qu'un champ
  sensible est affiché.
- **Accord explicite** (audit PRIV-01, 11/11/2026) : désactivée tant que l'utilisateur n'a pas répondu à la carte « Aider à améliorer
  Taipo ? » de l'accueil (`AnalyticsPreferences.consentAnswered`). Modifiable ensuite dans Mes données > « Partager les données
  d'utilisation ». Désactivée, `Analytics.track` ne rappelle plus le SDK. Les utilisateurs existants qui n'avaient jamais touché
  l'interrupteur voient la carte et sont considérés comme non consentants jusqu'à leur réponse.
- **Jamais bloquant** : d'après la doc du SDK, les envois se font sur un pool de fils d'arrière-plan, jamais sur le fil principal.
- **Types** : le SDK n'accepte que des `String` et des `Int` ; `AnalyticsProps.forSdk()` convertit les booléens en `"true"` / `"false"`
  (mots-clés) et les `Long` en `Int`.
- **Debug** : `Analytics.initialize` passe le mode explicitement (`TrackingMode.asDebug` si `BuildConfig.DEBUG`, sinon `asRelease`) :
  les builds debug vont au tableau de bord de test d'Aptabase, séparé de la production.

Propriétés de profil ajoutées par `Analytics.send` à **chaque** événement (tranches, jamais de valeur exacte ; logique dans
`UsageBuckets`, `:core`) :

| Propriété | Tranches | Source |
|---|---|---|
| `install_age` | `0_1d`, `2_7d`, `8_30d`, `gt_30d` | `PackageInfo.firstInstallTime` (conservée par Android lors des mises à jour) |
| `active_days` | `1d`, `2_3d`, `4_7d`, `8_30d`, `gt_30d` | nombre de jours (UTC) où au moins un événement a été envoyé |

Elles servent à estimer la rétention **sans identifiant** : Aptabase n'a pas d'utilisateur persistant, donc on filtre les
événements par profil (ex. `ai_action` avec `install_age = 8_30d` et `active_days = 4_7d`) au lieu de suivre une personne.
Le compteur de jours (`active_days` et `last_active_day` dans `AnalyticsPreferences`) reste sur l'appareil, suit la
sauvegarde Android comme `first_open_handled`, et n'avance pas quand la mesure est désactivée. Elles passent par le même filtre
(`AnalyticsProps.plus`) et comptent dans `MAX_PROPS` : le plus gros événement (`ai_action`, 4 propriétés) en a 6 au total, sous la limite de 8.

Propriétés système envoyées avec chaque événement (par le SDK) : version et build de l'app, version d'Android, langue et **modèle
de l'appareil** (la doc du SDK le cite ; l'ancien client maison ne l'envoyait pas).

## Catalogue

| Événement | Propriétés | Où |
|---|---|---|
| `model_download_started` / `_done` | `model` (`ultra_leger`, `leger`, `equilibre`, `performant`, `voice`) | `ModelDownloadWorker`, `VoiceModelDownloadWorker` |
| `model_download_failed` | `model`, `reason` (`network`, `server`, `no_space`, `corrupted`, `other`) | idem |
| `ai_action` | `type` (`correct`, `generate`, `transcribe`, `tone`, `translate`), `model`, `duration` (tranche), `success` (`true` / `false`) | `CorrectionAiController`, `PromptModeController`, `AiTranscriptionController`, `AiPanelController` (ton), `LiveTranslator` (traduction) |
| `ai_action_failed` | `type`, `model`, `cause` (`model_file`, `out_of_memory`, `model_incompatible`, `text_too_long`, `unexpected`) | idem (en plus de `ai_action` avec `success = false`) |
| `voice_input` | `mode` (`tap`, `hold`), `duration` (tranche d'écoute) | `VoiceController.stopRecording` |
| `autocorrect_undone` | aucune | `TaipoIme` (champ et prompt) |
| `clipboard_used` | `action` (`paste`, `pin`) | `ClipboardController` |
| `undo_used` | aucune | `UndoController` |
| `keyboard_language` | `lang`, `layout` (disposition choisie pour la langue : `azerty`, `qwerty`, `qwertz`, `qwerty_n`, `colemak`), `auto` | `TaipoIme.startInputView`, une fois par changement de langue |
| `keyboard_mode` | `mode` (`floating`, `docked`), `via` (`bubble` : bulle d'Entrée, `handle` : poignée glissée en bas ou TalkBack, `one_handed` : passage en mode une main) | `FloatingKeyboardWindow.apply`, à chaque détachement ou recollage depuis le clavier |
| `setting_changed` | `key`, `value` (`true` / `false` ou mot-clé) | `KeyboardSettingsActivity` (dont `swipe_typing` = `true` / `false`), `LanguagesActivity` (`language_added`), `LanguageDetailActivity` (`language_removed`, `letter_arrangement` = `<langue>_<disposition>`), `ThemeActivity` (`theme_choice` = `system` / `light` / `dark` / `dynamic` ; `accent_palette` = `violet` / `indigo` / `blue` / `lagoon` / `emerald` / `amber` / `raspberry` / `magenta` / `graphite` ; `keyboard_backdrop` = `plain` / `ribbons` / `bubbles` / `crystal` / `waves` / `hearts` / `flowers` / `processor` / `photo` (jamais l'image elle-même) ; `keyboard_backdrop_animated` = `true` / `false` ; `motion_style` = `spring` / `snappy` / `jelly` / `flight` / `drop` / `glide` / `sparks` / `pixels` / `heart` / `bloom` (règle aussi la bulle des touches) ; `keyboard_font` = `open_sans` / `system` / `inter` / `atkinson` / `lexend` / `nunito` / `manrope` / `ibm_plex_sans` / `literata` / `opendyslexic`) |
| `first_open` | aucune | `MainActivity.onCreate` via `Analytics.firstOpen`, une fois par installation |
| `keyboard_used` | aucune | `TaipoIme.onKeyPressed` via `Analytics.keyboardUsed`, à la première touche tapée de la journée (jour local), une fois par jour |
| `premium_paywall_shown` | `source` (`home`, `about`, `theme`, `prompts`, `clipboard_pin`) | `PremiumActivity.onCreate` |
| `premium_purchased` | `source` (idem, fenêtre de paiement seulement), `via` (`purchase_flow` : fenêtre de paiement ; `refresh` : achat trouvé en relisant les achats, ex. paiement en attente terminé plus tard), `currency` (ISO 4217 en minuscules : `eur`, `usd`…), `price` (`2.99`), `price_cents` (`299`, centièmes de la devise) : montant payé, dans la devise affichée par Google Play (`PurchaseAmount`) | `PremiumBilling`, achat payé et authentique, une fois par achat : la première fois qu'il est vu non confirmé (`PurchaseTracking`) |

Tranches de durée : `ai_action` `lt_1s`, `1_3s`, `3_10s`, `10_30s`, `gt_30s` ; `voice_input` `lt_5s`, `5_15s`, `15_60s`, `gt_60s`.

`ai_action` n'est pas envoyé pour une action annulée par l'utilisateur ni pour une génération interrompue (partielle).
Le mode chat est la génération par prompt : il compte sous `type = generate`.

## Compter les nouveaux utilisateurs (`first_open`)

Aptabase n'a pas d'identifiant d'appareil : le nombre d'événements `first_open` du tableau de bord EST le nombre de nouvelles
installations ouvertes (filtrer par période, version de l'app, langue ou pays du tableau de bord pour le détail).

- Envoyé à la première ouverture de l'application (écran d'accueil) **après l'accord**, ou au moment de l'accord, une seule fois : le réglage `first_open_handled`
  (`AnalyticsPreferences`) est mémorisé après l'envoi. Règles pures dans `FirstOpenPolicy` (`:core`, testées).
- **Mise à jour** : si l'écart entre la date d'installation et la dernière mise à jour dépasse 60 s, l'application est
  considérée comme déjà installée avant l'événement : rien n'est envoyé (sinon tous les utilisateurs existants seraient comptés
  comme nouveaux), et le réglage est mémorisé.
- **Mesure désactivée ou SDK absent** : rien n'est envoyé ni mémorisé ; la prochaine ouverture réessaie.
- **Limites** : une désinstallation puis réinstallation sans restauration de sauvegarde recompte l'utilisateur (pas
  d'identifiant pour le reconnaître) ; le réglage suit la sauvegarde automatique d'Android, donc un changement de téléphone
  avec restauration ne recompte pas. Une personne qui active le clavier sans jamais ouvrir l'application n'est pas comptée.
- **Tester** : désinstaller puis réinstaller (les dates d'installation et de mise à jour doivent être égales) ; « Effacer les
  données » ou une mise à jour par-dessus ne rejoue pas l'événement, car l'application est alors vue comme mise à jour.

## Compter les utilisateurs actifs du clavier (`keyboard_used`)

Les autres événements viennent de l'application ou d'actions précises du clavier : quelqu'un qui se contente de taper n'en
envoyait aucun. `keyboard_used` part à la **première touche** tapée chaque jour (lettres, espace, effacement, touches de
disposition, prompt compris), une seule fois par jour **local** de l'appareil : le nombre d'événements `keyboard_used` d'une
journée est le nombre d'appareils sur lesquels le clavier a servi ce jour-là (avec la mesure acceptée).

- Le jour envoyé est mémorisé (`keyboard_used_day` dans `AnalyticsPreferences`) après l'envoi, et gardé en mémoire pour ne pas
  relire le réglage à chaque touche. Règles pures dans `DailyKeyboardUse` (`:core`, testées).
- **Champ de mot de passe, mesure désactivée ou SDK absent** : rien n'est envoyé ni mémorisé ; la touche suivante réessaie.
- **Horloge** : un changement de fuseau qui recule d'un jour ne renvoie pas l'événement ; une horloge reculée de plus d'un jour
  ne bloque pas les jours suivants.
- **Tester** : taper une lettre, un événement `keyboard_used` apparaît dans le tableau de bord debug ; continuer à taper, puis
  fermer et rouvrir le clavier : aucun second événement le même jour.

## Lire la rétention dans Aptabase

Filtrer ou grouper par `install_age` et `active_days`. Exemple : parmi les événements `install_age = gt_30d`, la part de
`active_days = gt_30d` indique les utilisateurs fidèles. Ce sont des **proportions d'événements**, pas d'utilisateurs :
un utilisateur très actif pèse plus qu'un utilisateur occasionnel.

## Pas encore là

- `clipboard_used` avec `ai_attach` : le bouton « Action IA » du Smart Clipboard n'existe pas encore dans le code.
- `onboarding_step` : retiré à la demande d'Adrien (14/10/2026).

## À mettre à jour hors du code avant la publication

- Fiche Play, section « Sécurité des données » : données collectées « Activité de l'application » (interactions) et
  « Informations sur l'application et ses performances » (version), non liées à l'identité, chiffrées en transit, facultatives
  (désactivables). À confirmer contre le formulaire Play en vigueur.
- Politique de confidentialité du site (page de Taipo) : même texte que les sections 2 et 3 de l'écran Confidentialité.

## À vérifier sur appareil (rien n'a été compilé ni exécuté)

7. (tranches) Ouvrir un événement dans le tableau de bord debug : `install_age` et `active_days` présents. Sur une installation neuve : `0_1d` et `1d`.
   Mesure désactivée puis réactivée : le compteur n'a pas avancé pendant la pause.

0. Au premier build : la résolution de `com.github.aptabase:aptabase-kotlin:0.1.0` sur JitPack, et les imports `com.aptabase.*`
   (`Aptabase`, `InitOptions`, `TrackingMode`) dans `Analytics.kt`, écrits sans avoir pu lire le code du SDK. Le comportement hors ligne
   du SDK (réessai ou non) n'est pas documenté : le test 6 ci-dessous le dira.
1. Installer le debug, faire une correction IA, un collage, un Annuler, changer un réglage.
2. Ouvrir le tableau de bord Aptabase en mode debug : les événements doivent apparaître sous quelques secondes.
3. Désactiver la mesure, refaire une action : plus aucun événement.
4. Ouvrir un champ de mot de passe, utiliser le clavier : aucun événement.
5. (first_open) Désinstaller le debug, le réinstaller, l'ouvrir : un événement `first_open` dans le tableau de bord debug ; le
   fermer et le rouvrir : aucun second événement.
6. Mode avion, faire des actions, rétablir le réseau, faire une action : les événements en attente partent.

## Journaux de Google Play Billing

En plus d'Aptabase, la bibliothèque **Google Play Billing** (`com.android.billingclient:billing-ktx`, pass premium) envoie ses
propres journaux techniques à Google, sur `firebaselogging.googleapis.com` (vu dans logcat le 10/11/2026 :
`TRuntime.CctTransportBackend`, réponse 200). Ils passent par `com.google.android.datatransport` (`transport-runtime`,
`transport-backend-cct`), dépendances de la bibliothèque, et ne sont pas réglés par Taipo :

- Taipo ne leur donne aucun texte saisi ni aucune donnée de l'application : seule la bibliothèque décide de leur contenu
  (connexion au service de facturation, appels d'achat).
- Le réglage « Partager les données d'utilisation » ne les coupe pas : Google n'offre pas d'option pour les désactiver.
- Retirer `transport-backend-cct` des dépendances les supprimerait peut-être, mais n'a pas été essayé : la facturation pourrait
  ne plus fonctionner. À tester sur appareil avant de le faire.

À déclarer dans la fiche « Sécurité des données » du Play Store comme données collectées par un SDK tiers.
