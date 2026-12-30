# Plan : journal de frappe (build debug seulement)

Rédigé le 21/12/2026, validé, puis codé le même jour (étapes 1 à 4). Reste l'étape 5 : l'usage quelques jours.

## But

Remplacer les fautes fabriquées du banc par la vraie frappe de l'utilisateur, pendant quelques jours d'usage normal (en marchant ou
non). Pour chaque mot tapé, le journal note ce qui a été tapé, ce que le moteur a fait, ce que l'utilisateur a fait ensuite, et un
classement automatique. L'utilisateur peut y ajouter un commentaire sur le moment, par un bouton « bug » de la barre.

Ensuite : un bilan chiffré, les fautes ratées et les mauvaises corrections les plus fréquentes, des réglages proposés. Chaque cas
réel retenu devient un cas du banc (anonymisé), pour vérifier qu'un réglage le règle sans rien casser ailleurs. On compare aussi
avec Gboard sur des cas précis.

## Garde-fous

- **Build debug seulement** : tout le code passe par `BuildConfig.DEBUG`. Rien n'atteint la version Play.
- **Désactivé par défaut** : interrupteur « Journal de frappe » dans l'écran Debug de l'application. Tant qu'il est actif, le
  bouton « bug » est visible dans la barre : c'est aussi le témoin que le journal tourne.
- **Champs jamais notés** :
  - mots de passe et codes PIN (`SensitiveFieldPolicy`) ;
  - navigation privée et champs confidentiels (`IME_FLAG_NO_PERSONALIZED_LEARNING`) ;
  - e-mail, adresse web, terminal, nombres, téléphone : l'autocorrection n'y tourne pas, donc rien à mesurer ;
  - le champ de commentaire du journal lui-même.
- **Fichier local seulement**, dans l'espace privé de l'application. Aucun envoi réseau. Bouton « Partager le journal » (l'utilisateur
  choisit où l'envoyer) et bouton « Effacer le journal ». Taille plafonnée (20 Mo, les plus vieux jours partent d'abord).
- **Jamais dans le dépôt** : `typing-journal/` et `*.jsonl` ajoutés au `.gitignore`. Les cas versés au banc ne gardent que le mot
  tapé, le mot voulu et le mot précédent, sans le reste de la phrase.
- **Code temporaire et isolé** : un paquet `fr.junade.taipo.journal`, plus quelques appels dans `SuggestionController`. La liste des
  fichiers à retirer est tenue à jour en fin de ce plan.

## Ce qui est noté, mot par mot

Une ligne JSON par événement (format JSON Lines), un fichier par jour.

**Ligne « mot »**, écrite quand le mot est fini (espace, ponctuation, mot de la bande) :

- `id` (numéro du mot dans la journée), heure, langue, type de champ, application (nom du paquet, pour distinguer messages et
  recherche) ;
- `previous` : le mot précédent (contexte du moteur) ;
- `typed` : le mot tel que tapé ;
- `touches` : position de chaque appui sur sa touche (décalage horizontal et vertical, comme `TypedTouches`), quand le mot a été
  tapé lettre à lettre ;
- `gesture` : vrai si le mot a été glissé (le glissé n'est pas notre sujet, mais il faut le distinguer) ;
- `strip` : les trois mots de la bande au moment de finir le mot ;
- `correction` : ce que l'autocorrection a mis à la place (absent si rien), et sa marge de confiance ;
- `ending` : ce qui a fini le mot (espace, ponctuation, mot pris dans la bande).

**Origine de la décision** (dans la ligne « mot », ajouté le 21/12/2026 à la demande de l'utilisateur) : pourquoi le mot a été
corrigé, ou pourquoi il ne l'a pas été. La plupart de ces chemins existent déjà dans le moteur ; `DecisionTrace` (les compteurs debug
de la phase 6) en note une partie, il sera complété.

- `source`, qui a corrigé :
  - **dictionnaire, règle directe** : accent oublié (mot courant, mot rare ou mot personnel), apostrophe ou élision oubliée,
    contraction (« cest », « thats »), ligature, casse d'un mot personnel ou d'un prénom, chiffre tapé à la place d'une lettre ;
  - **dictionnaire, recherche** : type de faute (touche voisine, inversion, lettre oubliée ou en trop…), nombre de fautes (une, deux,
    trois), marge sur le second, mot gagnant (mot de la liste, mot personnel, prénom, ou plusieurs mots : espace oubliée ou ratée) ;
  - **correction de contexte** (« a » -> « à », accords en français) : sur le dernier mot ou sur le mot d'avant ;
  - **tournure habituelle** : le mot était juste, mais les habitudes mettent un autre mot à cet endroit.
- `influence`, ce qui a fait pencher une correction de recherche, en refaisant le calcul sans l'élément (seulement quand le journal
  est actif, donc sans effet sur le clavier normal) :
  - **habitudes** : le gagnant change sans elles, et lequel des trois signaux a joué (paire déjà acceptée, mot qui suit souvent le
    précédent, mot souvent tapé) ;
  - **mot précédent** (bigrammes) : le gagnant change sans lui ;
  - **position des appuis** : le gagnant change sans elle.
- `notCorrected`, pourquoi rien n'a été changé : mot connu, mot personnel, mot appris (gardé deux fois), aucun candidat, marge trop
  faible (le candidat est alors en gras dans la bande), mot court à deux fautes bloqué, correction refusée car annulée deux fois.

Le rejeu sur PC (étape 4) recalcule ces mêmes champs : on voit alors ce qu'un réglage change à l'origine des décisions, pas seulement
au résultat.

**Ligne « suite »**, écrite quand on apprend ce que l'utilisateur a fait de ce mot (référence `id`) :

- `undone` : correction annulée (retour arrière juste après) ;
- `picked` : un autre mot de la bande choisi à la place ;
- `edited` : l'utilisateur est revenu dans le mot plus tard (retour arrière jusqu'au mot, ou curseur replacé dedans) et l'a changé,
  avec le mot final. Suivi sur les 5 derniers mots du champ, tant que le champ reste ouvert.

**Ligne « note »**, écrite par le bouton « bug » (référence `id`) : un des quatre cas (ou « autre ») et le commentaire libre.

## Classement automatique

Calculé à l'analyse, d'après les lignes « mot » et « suite » :

1. **Bonne correction** : corrigé, et gardé.
2. **Mauvaise correction** : corrigé, puis annulé, remplacé par un mot de la bande ou modifié ensuite.
3. **Faute ratée** : pas corrigé, puis modifié ensuite ou remplacé par un mot de la bande. Une faute vue mais laissée telle quelle
   n'est pas détectable : la note de l'utilisateur la rattrape.
4. **Rien à dire** : pas corrigé, et gardé.

La note de l'utilisateur, quand elle existe, prime sur le classement automatique. Les deux restent dans le bilan, pour mesurer aussi
la justesse du classement automatique.

## Bouton « bug » et commentaire

- Icône « bug » dans la barre supérieure du clavier, à côté des boutons Paramètres, Smart Clipboard et Annuler, seulement quand le
  journal est actif.
- Un appui ouvre une petite fenêtre (activité au thème de boîte de dialogue, comme `ClipboardLabelActivity` : c'est le seul moyen de
  taper un commentaire avec le clavier lui-même) :
  - les 5 derniers mots tapés, le dernier choisi d'avance (on peut en choisir un autre) ;
  - quatre réponses toutes faites : « Bonne correction », « Mauvaise correction », « Faute pas corrigée », « Rien à dire », plus
    « Autre » ;
  - une zone de commentaire libre, facultative ;
  - « Enregistrer » ajoute une ligne « note » liée au mot choisi, puis la fenêtre se ferme et le champ de l'application reprend la
    main.
- Le champ de commentaire n'est jamais noté dans le journal.

## Étapes

1. **Cœur, en Kotlin pur (`:core`)** : le modèle des lignes, l'écriture JSON, le suivi des 5 derniers mots (« suite »), le
   classement, l'origine des décisions (`DecisionTrace` complété, calcul refait sans habitudes, sans mot précédent, sans position
   des appuis). Tests JVM, dont un qui vérifie que la trace ne change jamais le résultat.
2. **Branchement dans le clavier (`:app`)** : appels dans `SuggestionController` (mot fini, correction appliquée, annulée, mot de la
   bande, retour dans un mot) ; écriture du fichier hors du thread principal ; interrupteur, « Partager » et « Effacer » dans l'écran
   Debug.
3. **Bouton « bug » et fenêtre de commentaire.**
4. **Outil d'analyse** (dans le banc, sur PC) : lit un journal exporté, produit le bilan (taux de chaque cas, par type de faute :
   touche voisine, espace, accent, mot absent du dictionnaire, glissé) et **rejoue chaque mot dans le moteur actuel**. Un réglage se
   mesure alors aussitôt sur la vraie frappe, sans rien retaper. Le rejeu est approché : les habitudes et le dictionnaire personnel
   du téléphone n'y sont pas.
5. **Usage quelques jours**, puis export du fichier, bilan, discussion et réglages.

Chaque étape se termine par `qualityCheck`, les tests et la compilation Android de la CI, puis une PR vers `develop`.

## Mode d'emploi

1. Installer le build debug, ouvrir l'application, section **Debug** en bas de l'accueil, **Journal de frappe**, allumer
   « Noter la frappe ». Le bouton « bug » apparaît dans la barre du clavier au champ suivant.
2. Taper normalement. Le bouton « bug » ouvre la fenêtre de note sur un des 5 derniers mots du champ.
3. Même écran : **Partager le journal** (un seul fichier `typing-journal.jsonl`, tous les jours mis bout à bout), ou **Effacer**.
4. Sur PC, avec le banc compilé (voir docs/autocorrection-bench.md, ajouter `core/src/test/kotlin/fr/junade/taipo/bench/JournalAnalysis.kt`
   à la commande `kotlinc`) :
   `java -cp bench.jar fr.junade.taipo.bench.JournalAnalysis typing-journal.jsonl [--no-replay] [--cases=cas.tsv] [--engine=legacy]`.
   Le fichier du journal reste hors du dépôt.

Ce qui est noté en plus du plan : `rowHeight` (hauteur d'une rangée, pour rejouer les appuis) et, dans `origin`, la règle exacte
(`rule`, voir `DecisionTrace.Rule`), le chemin, le type de faute, le nombre de fautes, le gagnant (mot, mot personnel, nom, plusieurs
mots), la marge, et les corrections qu'aurait faites le dictionnaire sans habitudes (`withoutHabits`), sans mot précédent
(`withoutPrevious`) ou sans position des appuis (`withoutTouches`), texte vide pour « aucune ». Le glissé n'est pas noté : seul un mot
tapé lettre à lettre, fini par une touche ou par la bande, passe par l'autocorrection.

Limites connues : un mot dont la correction de contexte change le mot d'avant décale le repère du mot suivant (sa suite « modifié »
peut manquer) ; un mot effacé puis retapé plus de deux minutes après n'est plus rattaché au premier.

## Premier bilan : trois jours de frappe (23/12/2026)

3 316 mots, tous en français : 21,6 % de bonnes corrections, 1 % de mauvaises, 6,1 % de fautes ratées. Corrections faites
(tests : `JournalFindingsTest`, banc : six cas a/à ajoutés à `context-cases.tsv`) :

1. **a / à** (environ 40 cas, français) : `FrenchContextCorrector.excludesAvoirAfter`. « à » après un infinitif (« mettre a jour »,
   sauf après un déterminant : « le dîner a été »), après un nom au pluriel derrière son déterminant (« les tags a copier »), après un
   impératif et son pronom (« aide-moi a »), après « attention », « réponse », « prêt », « dédié », « rapport »..., et devant « jour »,
   « nouveau », « peine ».
2. **Accent choisi par le mot précédent** (bigrammes) : « en prive » -> « en privé », vers une forme plus courante que le mot tapé
   seulement (« A cause » reste « À cause »). Le mot inconnu sans accent prend la forme que le mot précédent attend.
3. **Mot personnel à deux fautes** (toutes les langues) : son bonus ne vaut plus qu'à une faute (« metrre » donnait « Merge »).
4. **Mots anglais courants** (toutes les langues sauf l'anglais) : `assets/dictionaries/english-words.txt` (tiré de `en.txt`,
   `tools/english-words/build.sh`). « release », « born », « skill », « timer » restent ; « credit » -> « crédit », « come » ->
   « comme », « fotos » -> « foto's » (néerlandais) se corrigent toujours.
5. **Mots rares parasites** (français seulement, `CorrectionConfidence.fixesRareNeighbours`) : « lez » -> « les », « masi » ->
   « mais » ; en anglais, de vrais mots rares (« ewe », « jut ») auraient été touchés.
6. **Apostrophe à la place de « n »** (français seulement, `apostropheSlips`) : « da's » -> « dans », « c'esr » -> « c'est ».
7. **Espace à la place d'une lettre** (toutes les langues) : `Autocorrection.joinedText`, « la gues » -> « langues ». Seulement si le
   mot d'avant n'a pas déjà été corrigé à son espace (« dern iere » : « dern » est devenu « dren » avant).
8. **Rejeu** (`JournalAnalysis`) : passe par `Autocorrection.correctedText` (contexte, mots personnels du journal) et compare le dernier
   mot. Il ne voit qu'un mot avant : « il a mange » ou « A envisager » y paraissent encore faux.

Non corrigés : « faite » / « faire », « me » / « le » (fautes sur des mots justes), « todo » (devient « toro »), « je ne declare »
(« déclaré »).

## Deuxième bilan : six jours de frappe (29/12/2026)

3 535 mots, tous en français : 23,7 % de bonnes corrections, 1,7 % de mauvaises (dont 10 signalées par une note), 3,5 % de fautes
ratées. Le classement comptait comme ratée la correction en gras touchée dans la bande au lieu de l'espace (71 cas) : c'est
désormais une bonne correction. Corrections faites (tests : `JournalFindingsDecemberTest`, `HabitSignalsTest` ; banc : onze cas a/à,
ou/où, la/là ajoutés à `context-cases.tsv`) :

1. **à / où / là** (39 fois choisis à la main dans la bande, français) : « a » après un verbe conjugué derrière son sujet (« je monte
   a ce », « j'arrive a », pas « il y a », « elle en a », « il nous a »), après « tendance », devant un infinitif après un mot sans
   déterminant (« l'histoire suivante a raconter ») ; « ou » après être (« t'en es ou de », « vous êtes ou là ») et devant « elle » ;
   « la » devant « que », un pronom sujet, « a », « mais », « et »... (« c'est la qu'il », « son menton la elle est »).
2. **Fautes apprises comme mots** (toutes les langues) : « ezt », « maos », « c'esr » étaient appris en deux usages, comptés à l'espace
   même quand le mot était effacé et retapé aussitôt. Un mot qui a disparu à la fin du mot suivant perd son usage (`HabitSignals`) ; à
   une faute de saisie d'un mot très courant, il faut six usages au lieu de deux (`Dictionary.learnedWordUsage` : vaut aussi pour les
   fautes déjà apprises).
3. **Faute sur un mot rare démentie par le mot précédent** (français, `fixesRareNeighbours`) : « pour el » -> « le », « va fair » ->
   « faire », « et mas » -> « pas », « donc kl » -> « il », « viens dr » -> « de », « demain maton » -> « matin », « l'autre foos » ->
   « fois », « peux daire » -> « faire » (pas « d'aire »). Le voisin doit être 100 fois plus fréquent et attendu après le mot précédent
   (20 paires au moins dans les bigrammes, 20 fois plus que le mot tapé).
4. **Inversion à côté d'un accent** (toutes les langues à accents) : `TrieSearch.isSwapAt` compare les lettres nues ; « derneire » ->
   « dernière », « premeire » -> « première », « maneire » -> « manière » (avant : « dernier », « premier », « majeure »). Banc : de
   +1,5 à +4 points sur les fautes d'accent de toutes ces langues.
5. **Lettre en trop au début** (toutes les langues) : « itoi » -> « toi » (pas « ito ») quand le mot sans sa première lettre est 1 000
   fois plus fréquent que le gagnant.
6. **Élision dont le mot porte une faute** (français, italien) : « cedt » -> « c'est » (pas « cet »), quand la forme élidée est 10 fois
   plus fréquente et que le mot précédent ne préfère pas le gagnant (« je sios » reste « sois », pas « s'ils »).

Non corrigés : faute à deux touches contre une faute à une touche (« trocuer » -> « trouer », « olimes » -> « limes », « daore » ->
« adore »), participes après un nom (« produits portés », « poing levé »), « rmoi » (« roi » : « moi » n'est que 26 fois plus courant),
mots trop abîmés (« redbuvblz », « tournun » pour « tout un »).

## Fichiers à retirer quand le journal ne sert plus

- `core` : paquet `fr.junade.taipo.journal` (et ses tests), `bench/JournalAnalysis.kt`, `TypedTouches.allOffsets`. `DecisionTrace`
  peut garder ses règles (les compteurs de debug de la phase 6 s'en servent).
- `app` : `diagnostic/TypingJournal.kt`, `diagnostic/TypingJournalActivity.kt`, `diagnostic/JournalNoteActivity.kt` et leurs
  déclarations dans le manifeste ; `JournalBarButton` (`BarUtilityButtons.kt`), ses appels dans `CorrectionBarView`,
  `ImeViewComposer` et `TaipoIme` (`startJournalField`, `journalPicked`) ; `journalWord` / `journalPicked` et le `DecisionTrace` de
  `autocorrectionFor` dans `SuggestionController` ; l'icône `ic_bug.xml` ; les textes `journal_*` et `home_debug_journal`, les
  identifiants `journal_*` (`ids.xml`), le bouton `button_debug_journal` de l'accueil, l'entrée `typing_journal_export` de
  `file_paths.xml`.
