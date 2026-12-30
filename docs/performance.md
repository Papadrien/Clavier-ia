# Performance mesurée (lot 3.6, P5)

Ajouté le 04/10/2026. **Non compilé ni exécuté** depuis l'environnement de développement (pas de compilateur,
pas d'appareil) : tout est à valider une fois sur le Pixel 9. Les versions `androidx.benchmark:benchmark-macro-junit4`
(1.4.1), `androidx.test.uiautomator` (2.3.0) et `androidx.profileinstaller` (1.4.1) sont à confirmer au premier
build (catalogue `gradle/libs.versions.toml`).

## Ce qui a été posé

- **Sections de trace** (`Tracing.kt`, objet `Sections`) : `Taipo.startInputView` (ouverture d'un champ),
  `Taipo.dictionaryLoad` (lecture + indexation d'un dictionnaire, hors thread principal), `Taipo.suggestions`
  (calcul de la bande de mots), `Taipo.autocorrection` (correction à l'espace). Visibles dans Perfetto, quasi
  gratuites sans trace. Aucun changement de comportement.
- **Variante `benchmark` de l'app** : copie de la release (R8 compris), signée avec la clé debug, avec
  `<profileable>` (`app/src/benchmark/AndroidManifest.xml`, absent de la release). Jamais publiée.
- **Module `:macrobenchmark`**, chargé **seulement sur demande** pour ne jamais gêner le build normal :
  `-Ptaipo.benchmark=true`, ou décommenter `taipo.benchmark=true` dans `gradle.properties` (nécessaire pour
  Android Studio).
  - `StartupBenchmark` : démarrage à froid, sans / avec profil.
  - `KeyboardBenchmark` : ouverture du clavier dans le champ de « Dictionnaire personnel » + frappe, sans / avec
    profil ; fluidité (`FrameTimingMetric`) et durée des 4 sections.
  - `BaselineProfileGenerator` : génère le profil de démarrage.
- `androidx.profileinstaller` ajouté à l'app (installe le profil hors Play Store ; sans fichier de profil, il ne fait rien).

## Mode d'emploi (Pixel 9 branché, écran déverrouillé, batterie > 50 %)

1. Mesures de base : `./gradlew :macrobenchmark:connectedBenchmarkAndroidTest -Ptaipo.benchmark=true`.
   Les résultats (JSON + traces `.perfetto-trace`) sont dans `macrobenchmark/build/outputs/`. Consigner ici les
   médianes (démarrage, `dictionaryLoad`, `suggestions`, `autocorrection`, images lentes). Aucun budget chiffré
   imposé (décision antérieure) : on compare avant / après.
2. Profil : lancer seulement `BaselineProfileGenerator`
   (`-Pandroid.testInstrumentationRunnerArguments.class=fr.junade.taipo.macrobenchmark.BaselineProfileGenerator`),
   récupérer le fichier `*-baseline-prof.txt` dans le dossier de résultats, le copier en
   `app/src/main/baseline-prof.txt`, puis relancer l'étape 1 : l'écart « avec profil » / « sans profil » est le gain.
3. Vérifier ensuite une release normale (`assembleRelease`) : le profil est embarqué automatiquement par AGP.

## Points d'attention

- **Frappe approximative** : les touches sont dessinées sur une vue unique (pas de noeuds d'accessibilité) ; `typeSomeKeys`
  clique à des positions en fraction de l'écran. Vérifier à l'oeil, une fois, que des lettres arrivent dans le champ
  (sinon ajuster `rows` / `columns` dans `Targets.kt`).
- Le clavier est activé / choisi par `ime enable` + `ime set` (composant `fr.junade.taipo/.TaipoIme`) : il reste le clavier
  courant après les tests ; le rechoisir au besoin.
- Si le nom d'une section change dans l'app, le changer aussi dans `Targets.kt`.
- Ne pas comparer des mesures prises sur des conditions différentes (température, batterie, autres applis).
- Un profil `baseline-prof.txt` mal formé ferait échouer la release : ne pas l'écrire à la main, le générer.

## Refonte graphique, lot 21 : performance (05/10/2026)

Audit du code de dessin après les lots 01 à 20, par relecture. **Non compilé ni exécuté** (pas de compilateur ni d'appareil
dans l'environnement de développement) : aucune mesure n'a été prise, les gains ci-dessous sont des allocations et des accès
évités, pas des millisecondes. À valider au premier build puis sur le Pixel 9.

### Ce qui était déjà bon (rien à changer)
- Aucun `Bitmap`, aucune image : seules les icônes du lanceur (PNG, imposées par Android) ; icônes du clavier en `VectorDrawable`.
- Aucun `Paint`, `Path` ni `Drawable` créé dans `onDraw` / `draw` : `KeyboardView`, `EmojiGridView`, `EmojiTabsView`,
  `PillKeyDrawable`, `RoundKeyDrawable` et `KeyboardBackgroundDrawable` préparent tout à la construction (`RectF` réutilisés).
- Polices Open Sans : 3 fichiers (≈ 130 Ko chacun), chargés une fois par processus (`TaipoType`), jamais dans `onDraw`. Polices du clavier au choix (pass premium) : 23 fichiers, ≈ 3,2 Mo en tout ; seule la police choisie est chargée, une fois.
- Fonds des barres : `PromptBarView` et `SuggestionStripView` créent leurs fonds une fois ; `renderZone` ne les change que
  quand l'état change.
- Release : R8 et `shrinkResources` actifs ; profil de démarrage prévu (voir plus haut).

### Corrigé
| Où | Problème | Correction |
| --- | --- | --- |
| `KeyboardView.onDraw` | chaque touche relisait 4 à 7 dimensions dans les ressources à chaque dessin (de l'ordre de 150 accès) | `DrawDimens` : lues une fois, relues à un changement de configuration ou de taille |
| `KeyboardView` (Maj actif, indices d'appui long, bulles) | une `String` créée par touche et par dessin (`uppercaseChar().toString()`, `char.toString()`) | dessin par un tampon `CharArray(1)` (`drawChar`) ; libellés non modifiés inchangés |
| `KeyboardView.keyboardWidth()` | un objet `KeyboardWidth` par appel (dessin, chaque toucher) | mis en cache, invalidé à un changement de taille ou de configuration |
| `KeyboardView.keyBounds()` | un `RectF` par dessin de la bulle d'agrandissement | `RectF` réutilisé |
| `KeyboardView.autoSizeTextPaint` / indices / bulles | `textSize` reposé sur le `Paint` à chaque touche | reposé seulement s'il change |
| `EmojiCatalog.load` (ouverture du panneau Emoji) | lecture + `hasGlyph` sur plusieurs milliers d'emojis **sur le fil principal à la première ouverture** | préchargé en tâche de fond dans `TaipoIme.onCreate` ; si le panneau s'ouvre avant la fin, il attend le même chargement (jamais pire qu'avant). Nouvelle section de trace `Taipo.emojiCatalog` |
| `CorrectionBarView` (vocal, menus), `SuggestionZoneView` (bouton Smart Clipboard) | un nouveau `Drawable` à chaque changement d'état | `ToggleBackgrounds` (un fond par état, créé au premier besoin) et cache des fonds du bouton vocal |
| `RecentEmojiBarView.setEmojis` | dimensions et taille de texte relues pour chaque emoji | lues une fois par appel |
| `fixedHeightTextDimen` | un `TypedValue` par appel pour lire le plafond de police (constant) | lu une fois |

Aucun comportement ni aucun rendu ne change : mêmes valeurs, mêmes formes, même zone tactile.

### Vu et laissé tel quel
- `ClipboardPanelView.setItems` reconstruit toutes les cartes à chaque changement : borné (20 entrées au plus + épinglés) et
  hors dessin ; un `RecyclerView` serait un changement d'architecture, hors du périmètre d'une refonte graphique.
- `EmojiTabsView.onDraw` lit encore 4 dimensions par dessin : il ne se redessine qu'au changement d'onglet.
- `ChatZoneView` crée un `GradientDrawable` par bulle : une fois par message, pas par jeton reçu.
- Polices : 3 × 130 Ko dans l'APK ; un sous-ensemble (latin) les réduirait, à décider avec la taille de l'APK en vue.

### À mesurer sur le Pixel 9 (rien n'est mesuré)
Mêmes conditions avant / après (batterie, température, autres applis), release ou variante `benchmark`.
1. Démarrage à froid et premier affichage : `StartupBenchmark` et `KeyboardBenchmark` (voir plus haut), section
   `Taipo.startInputView`.
2. Fluidité de frappe, animations : `FrameTimingMetric` du `KeyboardBenchmark` ; à l'oeil avec « Profile GPU rendering »
   (Options pour les développeurs) en tapant vite avec Maj actif.
3. Ouverture du panneau Emoji (la première fois après le démarrage, c'est le cas corrigé), du Smart Clipboard, de la barre IA :
   Perfetto, ou `adb shell dumpsys gfxinfo fr.junade.taipo framestats` juste après l'ouverture.
4. Mémoire : `adb shell dumpsys meminfo fr.junade.taipo` au repos, clavier ouvert, panneau Emoji ouvert, modèle IA chargé ;
   comparer à la version avant refonte (lot 14 : `Taipo-complet-52`) si disponible.
5. Vérifier à l'oeil que rien n'a bougé : lettres en majuscules (Maj et verrouillage), indices de chiffres, bulle
   d'agrandissement, bulle d'accents, rotation portrait / paysage (les dimensions sont relues à ce moment).

## Reste à faire

- [ ] `./gradlew assembleDebug testDebugUnitTest` (le code applicatif touché : `Tracing.kt`, `DictionaryLoader`,
      `SuggestionController`, `TaipoIme.onStartInputView`, `app/build.gradle.kts`).
- [ ] `./gradlew :macrobenchmark:connectedBenchmarkAndroidTest -Ptaipo.benchmark=true` sur le Pixel 9, consigner les mesures.
- [ ] Générer et committer `app/src/main/baseline-prof.txt`.
- [ ] Lot 21 : `./gradlew assembleDebug testDebugUnitTest ktlintCheck detekt` (fichiers touchés : `KeyboardView`, `BarStyle`,
      `CorrectionBarView`, `SuggestionZoneView`, `RecentEmojiBarView`, `TaipoDimens`, `EmojiCatalog`, `TaipoIme`, `Tracing`,
      `KeyboardBenchmark`, `Targets`) puis les mesures ci-dessus.

## Autocorrection : latence du moteur (phase 6, 01/11/2026)

`AutocorrectionLatencyTest` (`androidTest`) chronomètre `Autocorrection.correctedText` sur le vrai dictionnaire français, sur
l'appareil, avec quatre corpus fixes ; en build debug, `SuggestionController` écrit aussi un histogramme de latence dans logcat
(filtre `SuggestionController`). Mode d'emploi, lecture des chiffres et tableau à remplir : `docs/autocorrection-bench.md`,
« Phase 6 ». **Non compilé ni exécuté** depuis l'environnement de développement : aucune mesure n'a encore été prise.

Depuis l'étape 6 de la frappe en marchant (20/12/2026), le test compte cinq corpus (mots collés en plus) et mesure aussi la bande de
suggestions ; l'écran Diagnostic mémoire (build debug) donne les mêmes temps par langue sans ordinateur, avec la construction et la
mémoire de l'arbre du moteur. Seuils et chiffres sur PC : `docs/autocorrection-bench.md`, « Frappe en marchant, étape 6 ».

## Revue de code complète : performance (08/11/2026)

Compilé et testé (tests JVM de l'app et de `:core`), **pas mesuré sur appareil** : les gains ci-dessous sont des allers-retours,
des mises en page et des allocations évités, plus deux mesures sur le serveur de développement (bien plus rapide qu'un téléphone).

### Frappe
- **Lectures du champ en cache** (`InputTextCache`, `CachingInputConnection`, branchés par `TaipoIme.getCurrentInputConnection`).
  Avant : environ 8 lectures synchrones du champ par touche (aller-retour vers l'application du champ). Après : une lecture réelle
  au plus toutes les 500 ms pendant une frappe continue. `commitText` / `deleteSurroundingText` mettent le cache à jour sur place ; toute autre
  écriture, tout déplacement du curseur qui n'est pas l'écho de nos écritures et le délai de 500 ms le vident. Tests :
  `InputTextCacheTest`. **À surveiller sur l'appareil** : une application qui modifierait son texte sans déplacer le curseur
  (cas rare) ; le texte périmé ne dure alors pas plus de 500 ms. Pour couper le cache, faire renvoyer
  `super.getCurrentInputConnection()` par `TaipoIme.getCurrentInputConnection`.
- **Plus de mise en page complète à chaque touche** : `KeyboardView.layout`, `isShifted` et `isCapsLock` ignorent une valeur
  identique (les dispositions sont des instances en cache) ; `applyState` ne relit plus les préférences (disposition, multilingue)
  qu'au changement de langue ou à l'ouverture d'un champ.
- **Suggestions** : un seul calcul à la fois (`Dispatchers.Default.limitedParallelism(1)`), une demande déjà dépassée n'est
  pas calculée.
- `SpaceBetweenRow` (rangée de la barre) réutilise ses listes à chaque mesure.

### Mémoire et IA
- **Moteurs libérés** (`MemoryRelease`, `TaipoIme.onTrimMemory`) : modèle IA et modèle de dictée libérés quand Android manque
  de mémoire (toujours en mémoire critique, seulement clavier masqué en mémoire basse). Après 5 min de clavier masqué, seul le
  modèle IA est libéré : le modèle de dictée reste chargé (21/11/2026, léger et utilisé souvent). Ils se rechargent à la
  prochaine action. Les dictionnaires restent.
- **GPU (expérimental, toutes versions)** : `AiAcceleration`, interrupteur « Utiliser le GPU » de l'écran « Modèle IA ». Repli
  automatique sur le processeur si le moteur refuse le GPU, ou si une réponse échoue sur GPU (réponse relancée sur le processeur) ;
  un plantage natif pendant l'essai est détecté au démarrage suivant et coupe le GPU. `libOpenCL.so` et `libvndksupport.so` sont
  déclarées dans le manifeste (`uses-native-library`), comme l'exige LiteRT-LM pour le GPU depuis Android 12.

### Dictionnaires
- **Lecture sur octets** (`WordForms.parseFrequencyBytes`) : aucune chaîne créée pour les lignes écartées (470 000 sur 740 000 en
  français). Même résultat que l'ancienne lecture sur les 7 listes (`WordFormsParseTest`). Mesure sur le serveur : environ
  65 ms au lieu de 150 ms pour le français, une fois le code chauffé.
- Mesure de l'empreinte (serveur, JVM) : français environ 35 Mo (dont 26 Mo pour la table des fréquences) et environ 1,1 s de
  chargement à froid. Table compacte branchée le 09/11/2026 : voir « Diagnostic mémoire sur le téléphone » plus bas.

### Toujours à faire sur l'appareil
1. `./gradlew :macrobenchmark:connectedBenchmarkAndroidTest -Ptaipo.benchmark=true` avant / après cette revue, consigner les médianes.
2. Générer le profil de démarrage (`BaselineProfileGenerator`), le copier en `app/src/main/baseline-prof.txt`.
3. Essayer le GPU (bouton debug) et comparer la vitesse de génération.

## Diagnostic mémoire sur le téléphone (08/11/2026)

Sans ordinateur, le journal du système n'est pas lisible : l'écran **Diagnostic mémoire** (builds debug, section Debug en bas
de l'accueil) mesure sur le téléphone, pour chaque langue en service :
- la table des fréquences actuelle (`HashMap<String, Long>`) : mots, mémoire, temps de lecture ;
- le prototype compact `CompactWordTable` (core) : tous les mots dans un seul tableau de caractères, fréquences dans un
  tableau, table de hachage d'entiers ; mémoire, temps de construction, part de la table actuelle ;
- la vitesse de recherche des deux tables (mots présents et absents) ;
- le dictionnaire complet tel que le clavier le construit (mémoire, chargement), la durée de 100 corrections types
  (deux lettres inversées dans des mots courants) et de 100 calculs de la bande de suggestions.

« Copier les résultats » met le texte dans le presse-papiers. Aucun mot n'est rapporté.

### Mesures du 09/11/2026 (Pixel 9, Android 17, build debug, français)

Tas Java max 256 Mo ; tas utilisé au départ 28,8 Mo, natif 70,3 Mo. Liste française : fichier de 8,7 Mo, 251 704 mots gardés.

| Mesure | Résultat |
| --- | --- |
| Table `HashMap` | 15,4 Mo, lecture 204 ms |
| Table compacte (fréquences en `Long`) | 8,8 Mo (56 % de la `HashMap`), construction 130 ms |
| Recherche d'un mot | `HashMap` 37 ns, compacte 164 ns (voir la remarque plus bas) |
| Dictionnaire complet | 21,0 Mo, chargement 1 053 ms |
| Étapes du chargement | table 163 ms, noms 3 ms, proximité 1 ms, **bigrammes 690 ms**, construction 194 ms |
| Premières utilisations | lettre suivante 77 ms, première correction 5,9 ms, premières suggestions 46 ms |
| Correction à l'espace (100 fautes types) | médiane 2,36 ms, p95 4,47 ms, max 9,33 ms |
| Bande de suggestions (100 débuts de mot) | médiane 0,05 ms, p95 0,30 ms, max 2,45 ms |

Lecture des résultats :
- Les bigrammes faisaient 65 % du chargement. La lecture par lignes (`split`, chaînes, `HashMap<Long, Int>` en boîtes) est
  remplacée par une lecture sur octets (`NgramModel.parseBytes`) : empreintes calculées en décodant l'UTF-8 au fil de la
  lecture, tableaux d'entiers triés. Résultat identique sur les 5 fichiers livrés (`NgramModelTest`). Sur le serveur :
  52 à 105 ms au lieu de 135 à 360 ms.
- La table compacte gagne 6,6 Mo. Sa recherche paraît 4 fois plus lente, mais la mesure avantage la `HashMap` : les mots
  cherchés y sont toujours les mêmes chaînes, dont le hash est gardé en cache. Dans le clavier, les mots cherchés sont neufs.
  La table compacte lit désormais elle aussi le hash en cache d'une `String`. Quelques centaines de recherches par
  correction : l'écart reste de l'ordre de quelques dizaines de microsecondes.
- La table compacte est branchée dans `Dictionary` (`frequencies`), avec des fréquences en `Int` quand elles tiennent
  (environ 1 Mo de moins ; toutes les listes livrées sont sous 30 millions). Le paramètre du constructeur ne servait pas qu'à
  la construction : le `lazy` des prénoms rares le capturait, ce qui gardait la `HashMap` en mémoire. Il ne sert plus qu'aux
  candidats et est libéré ensuite. Sur le serveur (JVM) : dictionnaire français 19,5 Mo au lieu de 28,9 Mo, construction
  inchangée, correction environ 8 % plus lente (0,66 ms au lieu de 0,60), bande de suggestions environ 25 % plus lente
  (26 µs au lieu de 21).
- Tout ce qui sert à la frappe reste très en dessous d'une image (16 ms). (Le modèle de la lettre suivante, 77 ms à la
  première demande, a été retiré avec les zones de frappe adaptatives le 04/12/2026.)

**À refaire sur le Pixel 9** avec cette version : la ligne « Dictionnaire complet » (mémoire attendue autour de 14 Mo) et
l'étape « bigrammes » (attendue autour de 200 ms), ainsi que les durées de correction et de suggestions.
