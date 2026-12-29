# Banc de mesure de l'autocorrection (phase 0 de la refonte)

Avant de refondre l'autocorrecteur (score unifié, décision de déclenchement, contexte français : voir le plan du
30/10/2026), on mesure le moteur actuel. Chaque phase suivante est jugée sur ces chiffres : elle doit améliorer sa
cible **sans faire monter les fausses corrections**.

## Ce qui est mesuré

Le banc (`core/src/test/kotlin/fr/junade/taipo/bench/AutocorrectBench.kt`) charge le vrai `dictionaries/fr.txt` avec les
mêmes seuils que `DictionaryLoader` (mots vus 5 fois, candidats à partir de 100, clavier AZERTY, prénoms). Rien n'est
appris : ni habitudes, ni dictionnaire personnel. Tirages reproductibles (graine fixe).

| Mesure | Contenu | Sens |
|---|---|---|
| `typos.<jeu>.<type>.ok` | 1 000 fautes de frappe par type : touche voisine, lettre oubliée, doublée, ajoutée, inversion, accent oublié, apostrophe oubliée | plus haut = mieux |
| `typos.<jeu>.ok / missed / wrong` | bien corrigées / non corrigées / remplacées par un autre mot que l'attendu | `wrong` plus bas = mieux |
| `typos.<jeu>.surMotValide` | fautes qui tombent sur un mot valide (le dictionnaire ne peut pas les voir ; non comptées ci-dessus) | information |
| `valides.<jeu>.faux` | mots justes remplacés par un AUTRE mot : la fausse correction | plus bas = mieux |
| `valides.<jeu>.restaure` | mots justes dont on rétablit l'accent ou la majuscule d'un prénom (« ca » → « ça », « kevin » → « Kévin ») : voulu | information |
| `phrases.justes.changees` | phrases justes (`sentences-ok.txt`) que le moteur modifie | doit rester à 0 |
| `contexte.<catégorie>.ok` | phrases fautives de `context-cases.tsv` frappées mot par mot, comparées à la phrase attendue | plus haut = mieux |
| `longues.<jeu>.deux/trois.ok / wrong` | mots de 8 lettres ou plus abîmés par 2 ou 3 erreurs aléatoires : bien rétablis / remplacés par un autre mot (hors totaux `typos.*`) | `ok` plus haut, `wrong` plus bas |
| `inconnus.<jeu>.faux` | mots courants retirés des listes puis tapés (imitent prénoms, argot, termes techniques) et remplacés par un autre mot | plus bas = mieux ; borne pessimiste, à lire d'une phase à l'autre |
| `accentfaute.<jeu>.ok / wrong` | mot accentué tapé sans ses accents ET avec une faute de frappe (« delws » pour « děláš »), 1 000 tirages, hors des totaux `typos.*` (19/11/2026) | `ok` plus haut, `wrong` plus bas |
| `bande.typos.<jeu>.rattrapage.ok` | fautes de `typos.*` mal ou non corrigées dont le bon mot est quand même dans la bande juste avant l'espace (03/12/2026) | plus haut = mieux |
| `bande.fautes.ok`, `bande.fautes.rattrapage.ok` | fautes des phrases mises de côté : bon mot dans la bande avant l'espace ; et, parmi celles mal ou non corrigées, part que la bande rattrape (03/12/2026) | plus haut = mieux |
| `frappe.<jeu>.ok / missed / wrong` | 2 000 mots tapés avec un doigt imprécis sur la disposition de la langue (appuis gaussiens autour du centre de la touche visée, dans les deux directions) dont au moins un appui tombe sur une autre touche, corrigés avec la position des appuis ; `frappe.<jeu>.sansPosition.*` : les mêmes, sans la position (04/12/2026) | `ok` plus haut, `wrong` plus bas |
| `marche.deux.<jeu>.ok / missed / wrong` | 2 000 mots de 3 à 7 lettres abîmés par **deux** fautes de doigt (touche voisine pondérée comme un appui gaussien d'écart-type 0,4, lettre oubliée, doublée, inversion), à distance exacte 2, sans mot précédent ; sous-totaux `.3-4`, `.5`, `.6-7` par longueur du mot visé (frappe en marchant, 18/12/2026) | `ok` plus haut, `wrong` plus bas |
| `marche.frappe.<jeu>.*` | la simulation de `frappe.*` avec un écart-type 1,6 fois plus grand (0,4 largeur de touche), avec et sans position des appuis (18/12/2026) | `ok` plus haut, `wrong` plus bas |
| `accentfaute.deux.<jeu>.ok / missed / wrong` | mot à accent ou à apostrophe tapé sans eux, plus **deux** touches voisines ratées (« dpnr » pour « don't ») ; mots d'au moins 4 lettres une fois tapés ainsi ; une lettre qui a sa touche (å, ä, ö, æ, ø, ñ) n'est pas un accent (18/12/2026) | `ok` plus haut, `wrong` plus bas |
| `marche.espace.lettre / oubli .ok / missed / wrong` | 1 000 paires de mots consécutifs où l'espace est remplacée par une lettre voisine de la barre d'espace (« jesuisnla »), et 300 où elle est oubliée (« bonjourtoi ») ; attendu : les deux mots séparés (18/12/2026) | `ok` plus haut, `wrong` plus bas |
| `marche.cas.<catégorie>.ok` | cas fixes de `walking-cases.tsv` (fr, en, de, es, it), frappés mot par mot comme `contexte.*` (18/12/2026) | plus haut = mieux |
| `prediction.motSuivant.ok` | mots de 6 lettres et plus des phrases mises de côté proposés après l'espace qui les précède, avant toute lettre, sans habitudes (bigrammes livrés, 03/12/2026) | plus haut = mieux |

Deux jeux de mots : **courants** (tirés au prorata de la fréquence : ce que l'on tape vraiment) et **varies** (tirés
uniformément parmi les mots proposables : plus difficile). Le temps de `correctionFor` est affiché (p50, p95, p99, max) mais
sur cette machine seulement : il ne remplace pas une mesure sur le Pixel 9.

La frappe est simulée comme au clavier : à chaque espace ou ponctuation, correction du dictionnaire puis correction de
contexte français, dans l'ordre de `SuggestionController.autocorrectionFor` (sans la tournure habituelle ni les
habitudes).

## Lancer le banc

Hors Gradle, depuis la racine du projet (même méthode que `tools/PruneDictionaryTypos.kt`) :

```
kotlinc core/src/main/kotlin core/src/test/kotlin/fr/junade/taipo/bench/AutocorrectBench.kt -include-runtime -d bench.jar
java -cp bench.jar fr.junade.taipo.bench.AutocorrectBenchKt
```

`--lang=<code>` choisit la langue (fr par défaut ; en, es, de, it, pt, nl, pl, ro, cs, hu, sv, da, nb, fi), avec la disposition
d'origine de la langue. Depuis l'étape 4 de la frappe en marchant (18/12/2026), le banc mesure **le nouveau moteur de recherche**
(`SearchEngine.TRIE`), comme l'application : compter 3 à 4 minutes par langue sur un PC à 4 cœurs, les 15 langues en parallèle en
environ 16 minutes. Sur une console qui n'est pas en UTF-8, ajouter `-Dstdout.encoding=UTF-8` pour voir les accents.

`--write-baseline` enregistre une nouvelle référence dans `tools/autocorrect-bench/baseline.txt` (ou `<code>/baseline.txt`).

`--engine=legacy` mesure le moteur de recherche d'origine, sur les mêmes tirages, le temps qu'il reste dans le code (une version, en
debug) ; avec `--write-baseline`, sa référence va dans `baseline-engine-legacy.txt` (ou `<code>/baseline-engine-legacy.txt`), que
`AutocorrectBaselineTest` ne vérifie pas. Environ 1 min 30 par langue. Avant l'étape 4, c'était l'inverse : moteur d'origine par
défaut et `--engine=trie` pour le nouveau (référence `baseline-trie.txt`, devenue `baseline.txt`).

`--latency` ne mesure que les temps du moteur sur cette machine (étape 6 de la frappe en marchant, 20/12/2026) : construction et
mémoire de l'arbre, puis p50, p95, p99 et max de la correction (une faute, deux fautes, mots collés) et de la bande (début de mot, mot
faux), sur des tirages fixes de mots fréquents (`LatencyBench`). Environ une minute par langue ; se combine avec `--lang` et
`--engine=legacy`. Ces chiffres comparent deux versions du moteur ; les seuils du plan se vérifient sur téléphone (voir la section
« étape 6 » plus bas).

Dans Gradle : `AutocorrectBaselineTest` (module `core`) relance le banc et échoue si l'une des mesures se dégrade par
rapport à la référence (tolérance 0,05 point), si un cas de contexte qui passait échoue, ou si une phrase juste est
changée. Une amélioration ne le fait pas échouer. Il est ignoré si `dictionaries/fr.txt` ou la référence sont
introuvables. Les 15 langues ajoutent environ 11 minutes aux tests du module `core` (mesuré le 18/12/2026 sur 4 cœurs : 1 min 30 pour
le français, contre 55 s avant les mesures de frappe en marchant).

**Changer la référence** : seulement après une phase voulue, en relançant avec `--write-baseline` et en relisant la
différence de `baseline.txt` ; jamais pour faire passer une régression.

## Jeux de test

- `tools/autocorrect-bench/sentences-ok.txt` : 214 phrases françaises justes, dont les pièges (a/à, ou/où, la/là,
  homophones corrects, élisions, traits d'union, ligatures) et, depuis le 18/12/2026, des mots en n, b, v, c que la coupure d'un
  mot en deux ne doit jamais séparer (« bonne », « avance », « combien », « canne », « vivant ») ; mêmes ajouts en en, de, es, it.
- `tools/autocorrect-bench/walking-cases.tsv` (et `en/`, `de/`, `es/`, `it/`) : une vingtaine de cas fixes de frappe en marchant
  par langue (« lecple » → « l'école », « jesuisnla » → « je suis là », « seebyou » → « see you »), même format que
  `context-cases.tsv`. Les cas en échec sont dans la référence, préfixés `marche:` : un cas qui passait et ne passe plus fait
  échouer `AutocorrectBaselineTest`.
- `tools/autocorrect-bench/context-cases.tsv` : 128 cas « phrase fautive → phrase attendue » répartis en catégories :
  a/à, ou/où, la/là, participe, ce/se, on/ont, son/sont, c'est/s'est, leur/leurs, ça/sa, et/est, peu/peut, accents,
  ligatures, trait d'union, noms, fautes de frappe. Y figurent les cas signalés le 10/10/2026. Ajouter un cas = ajouter une
  ligne (`catégorie<TAB>tapé<TAB>attendu`), puis régénérer la référence.

## Référence au 30/10/2026 (moteur avant refonte, sur les 117 phrases et 101 cas de l'époque ; les jeux ont grandi depuis)

| Mesure | courants | varies |
|---|---|---|
| Fautes bien corrigées | 90,84 % | 92,57 % |
| Fautes non corrigées | 3,54 % | 1,47 % |
| Fautes remplacées par un mauvais mot | 5,61 % | 5,96 % |
| Mots justes remplacés par un autre mot | 0,00 % | 0,02 % |
| Phrases justes changées | 0 / 117 | |
| Cas de contexte réussis | 51 / 101 (50,5 %) | |

Par type de faute (courants) : voisine 86,3 %, oubli 75,1 %, doublon 88,4 %, inversion 94,2 %, ajout 95,1 %, accent 96,8 %,
apostrophe 100 %. Le point le plus faible est la **lettre oubliée** (75 %).

Contexte : réussis à 100 % : accents, noms ; a/à 57 %, ou/où 71 %, la/là 40 %, participe 90 % ; à **0 %** : ce/se, on/ont,
son/sont, leur/leurs, et/est, peu/peut, ligatures œ.

## Ce que le banc a déjà montré

1. **Plantage corrigé** : `Dictionary.elidedWord` plantait (`NoSuchElementException`) quand le rétablissement des accents
   d'un mot élidé donnait une forme fléchie absente des listes (« loles » → « olés »). Corrigé (la forme fléchie n'est plus
   retenue pour une élision) et couvert par `DictionaryElisionInflectedTest`.
2. **Élisions absurdes** parmi les mauvaises corrections : « mour » → « m'our », « jous » → « j'ous », « mensais » → « m'ensais »,
   « cait » → « c'ait ». Cible de la phase 3 (décision de déclenchement : une élision doit mener à un vrai mot et à une vraie
   forme élidable).
3. Une partie des « mauvaises corrections » est un vrai choix ambigu (« fien » → « fine » ou « rien » ?) : la baisse de
   `wrong` visée est limitée, c'est surtout `missed` et `valides.faux` qu'il faut surveiller.

## Journal des phases

### Phase 1 : canoniseur français (30/10/2026)

Nouveaux fichiers : `FrenchCanonicalizer` (apostrophes typographiques, ligatures), `FrenchHyphenation` (traits d'union),
branchés dans `Dictionary.correctionFor` et `FrenchContextCorrector.correct`.

- **Ligature œ** : « coeur » → « cœur », « oeuvre » → « œuvre », « soeur », « voeux », « noeud », « boeuf », « oeil »,
  « manoeuvre », « oedème »... Règle portée par les données : la forme avec « œ » doit exister dans les listes et peser au
  moins 1/3 de la forme « oe » (« phoenix », « moelleux », « moelle », « poète », « coefficient » ne changent jamais).
  Marche aussi après une élision (« l'oeil » → « l'œil ») et avec un accent oublié (« oedeme » → « œdème »).
- **Traits d'union** : « est ce que », « qu'est ce que », « n'est ce pas » (jamais après un sujet : « il est ce que » reste
  intact) ; « va t il » → « va-t-il » ; « dis moi », « dépêche toi », « rends lui » (impératif en début de proposition,
  seulement avec moi / toi / lui) ; une trentaine de locutions figées (« rendez vous », « au dessus », « grand père »,
  « c'est a dire », « aujourd hui », « celui ci », « là bas »...).
- **Volontairement non couvert** : « dit il » (« je lui ai dit il y a longtemps »), « est il » sans -t-, « peut être » en
  deux mots, « fais le » / « écoutez vous » (autre sens possible sans le mot suivant).
- **Majuscules accentuées** : déjà gérées par le moteur (« Apres » → « Après », « A demain » → « À demain ») ; rien à ajouter.
- **Espace fine insécable avant ; : ! ?** : non faite (aucune application de messagerie n'en veut par défaut) ; à reprendre
  seulement derrière un réglage, si vous le souhaitez.

Résultat : cas de contexte 50,5 % → 68,0 %, `ligatures` 0 → 100 %, `trait-union` 20 → 100 %, aucune phrase juste changée
(19 phrases de pièges ajoutées), aucune fausse correction de plus (`valides.*.faux` inchangé), fautes de frappe
inchangées. Un test existant a changé de résultat attendu : « vis a vis » donne maintenant « vis-à-vis ».

### Phase 2 : score unique des candidats (31/10/2026)

Nouveau fichier : `CandidateScore` ; `Dictionary.correctionFor` ne compare plus ses candidats par une cascade de critères
mais par un score additif (fréquence, coût de saisie, inversion, habitudes, mot personnel). La distance d'édition reste le
critère dominant, et deux scores identiques restent une ambiguïté (aucune correction).

- **Mesure avant de choisir** : le banc a été relancé sur une copie du moteur avec des poids réglables. Avec un poids de coût
  de saisie élevé, le score reproduit **exactement** l'ancienne cascade (mêmes chiffres au centième). Baisser ce poids (laisser
  la fréquence passer devant la proximité des touches) dégrade les résultats : la proximité doit rester prioritaire. Le seul
  réglage qui améliore est le poids de l'inversion : elle n'est plus un critère absolu mais un bonus (e^4, environ 55 fois la
  fréquence), de sorte qu'un mot beaucoup plus fréquent peut passer devant une inversion à coût de saisie égal.
- **Hiérarchie conservée** : mot personnel > paire acceptée > contexte > usage > coût de saisie > fréquence (`CandidateScoreTest`).
  Les 440 tests du module `core` existants passent, dont ceux des habitudes.
- **Résultat sur le banc** (avant -> après) : fautes courantes bien corrigées 90,84 -> 91,67 % (mauvaises corrections
  5,61 -> 4,79 %) ; touche voisine 86,3 -> 87,3 %, lettre oubliée 75,1 -> 78,5 %, doublon 88,4 -> 89,5 %, ajout 95,1 -> 95,6 % ;
  inversion 94,2 -> 94,0 % (le prix du réglage). Fautes variées (mots rares) : 92,57 -> 92,50 % (-0,07, mauvaises corrections
  5,96 -> 6,03 %). Fausses corrections de mots justes, phrases justes et cas de contexte : inchangés. Temps par correction
  inchangé (p50 environ 0,3 ms sur cette machine).
- **Test modifié** : « une inversion l'emporte sur un mot plus fréquent » ne vaut plus pour un mot 100 000 fois plus fréquent
  (dictionnaire de test sans proximité des touches) ; avec le vrai clavier, « teh » reste « the » (une inversion coûte 2, une
  lettre en trop 4).
- **Pour la phase 3** : le score est maintenant une valeur numérique, donc on peut mesurer la marge entre le meilleur
  candidat et le suivant (confiance) et la comparer à un seuil par type de faute.

### Phase 3 : décision de déclenchement (31/10/2026)

Nouveaux fichiers : `CorrectionConfidence` (type de faute, seuils, règles), `CandidateContest` (meilleur candidat, suivant,
marge). `Dictionary.correctionFor` ne retient plus un drapeau « ambigu » mais la **marge** entre le meilleur candidat et le
suivant (même distance d'édition, en unités de ln(fréquence)), comparée à un seuil par type de faute. Le bandeau de
suggestions et l'autocorrection passent par la même fonction : le mot en gras reste celui qui sera appliqué.

- **Ce que le plan prévoyait et ce que les mesures ont montré.** Le plan parlait d'un seuil « plus bas qu'aujourd'hui ». Or
  aujourd'hui il n'y en a pas : dès que le meilleur candidat bat le suivant d'un cheveu, il est appliqué. Un seuil de marge ne
  peut donc que rendre le moteur **plus prudent**. Le levier qui permet de corriger plus quand la confiance est forte est
  ailleurs : la distance 3 sur les mots longs (ci-dessous). Une règle sur les « mots valides mais rares » a été mesurée et
  écartée : elle ne touche que 0,8 % des fautes et se trompe une fois sur cinq.
- **Seuils (français, `CorrectionConfidence.STANDARD`)** : inversion 0,75 ; touche voisine 0,25 ; lettre oubliée 0,25 ; lettre en
  trop 0,5 ; autre substitution 0,5 ; deux erreurs 0,5 ; trois erreurs 6,0. Une marge de 0,7 équivaut à un mot deux fois plus
  fréquent à coût de saisie égal. Les habitudes et le mot personnel pèsent des millions dans le score : un candidat qu'ils
  soutiennent passe toujours. Une égalité stricte (marge nulle) ne corrige jamais.
- **Trois erreurs sur les mots longs** : à partir de 8 lettres, si rien n'est trouvé à distance 2 ou moins, la recherche passe à 3,
  avec une marge d'au moins 6 et un coût de saisie d'au plus 12 (seulement si l'appelant n'a pas limité la distance).
- **Élisions absurdes** : après une lettre élidée, il faut au moins 4 lettres (« mour » ne devient plus « m'our », « jous » plus
  « j'ous »), et « c' » ne s'élide que devant « e » (« c'est », « c'était » ; « cait » n'est plus « c'ait »).
- **Autres langues** : `CorrectionConfidence.NONE` (comportement d'avant). Le calibrage n'a été fait que sur le français ;
  `Dictionary.withFrequencies` garde `NONE` par défaut, donc les tests existants sont inchangés.

**Méthode de calibrage.** Ni `kotlinc` ni Gradle n'étaient disponibles : le banc Kotlin n'a **pas été lancé**. Les seuils ont été
calés sur un portage Python de la recherche de candidats (mêmes distances, mêmes coûts de saisie AZERTY, même score, même
`fr.txt`, 300 fautes par type et par jeu). Ce portage n'a pas les étapes qui précèdent la recherche (accents, élisions,
contractions) : ses chiffres absolus diffèrent du banc Kotlin (95,1 % contre 91,67 % avant), seules les **différences** comptent.

| Estimation (portage Python) | avant | après |
|---|---|---|
| Fautes courantes : bien corrigées / non corrigées / mal corrigées | 95,1 / 0,0 / 4,9 | 94,4 / 1,6 / 4,0 |
| Fautes variées : bien corrigées / non corrigées / mal corrigées | 91,4 / 0,0 / 8,6 | 90,9 / 1,5 / 7,6 |
| Mots courants retirés des listes et remplacés (courants / variés) | 98,9 / 92,9 | 90,2 / 85,0 |
| Mots longs à 3 erreurs bien rétablis (courants / variés) | 0 / 0 | 77 / 75 |
| Mots longs à 3 erreurs remplacés par un autre mot | 12 / 9 | 15 / 11 |

Par type (courants) : touche voisine 95,0 -> 94,0 ; lettre oubliée 83,7 -> 82,0 ; doublon 98,0 -> 97,3 ; inversion 100 -> 100 ;
ajout 98,7 -> 98,7. Les seuils sont volontairement bas : à 0,5 pour tous les types, les bonnes corrections perdent environ 1 point
pour environ 1,2 de mauvaises corrections en moins, à 1,0 environ 3 points pour 2,3. La table est dans `CorrectionConfidence`,
un seul endroit à régler.

**À faire au premier build** (rien n'est compilé) :
1. lancer les tests du module `core` ;
2. lancer le banc (`kotlinc ... AutocorrectBench`) et relire le rapport ;
3. `AutocorrectBaselineTest` peut échouer : quelques mesures `.ok` baissent volontairement de moins de 1 point (voir ci-dessus).
   Si les baisses sont de cet ordre, régénérer la référence avec `--write-baseline` et relire la différence de `baseline.txt` ;
   si elles sont nettement plus grandes, relever ou baisser les seuils de `STANDARD` plutôt que d'accepter la référence ;
4. vérifier la latence sur le Pixel 9 : la recherche à trois erreurs ne tourne que pour un mot d'au moins 8 lettres sans
   aucun candidat plus proche (noms, adresses, termes techniques), mais à chaque frappe.

### Phase 4 : contexte français déclaratif, homophones (31/10/2026)

Nouveau fichier : `FrenchConfusions` (le moteur et **la table de règles**), branché dans `FrenchContextCorrector.correct` après
a / à, ou / où et la / là. Chaque règle dit *quel mot, remplacé par quoi, dans quel contexte* : mot précédent (en sautant « ne »
si besoin), mot d'avant, mot suivant, début de phrase, ponctuation juste après. Une règle sans contexte est refusée au
chargement (sauf « d'ou », qui n'existe pas). Les règles qui regardent le mot suivant attendent qu'il soit tapé (correction à
rebours, comme a / à), donc ne s'appliquent pas juste après une annulation. Une ponctuation entre deux mots coupe le contexte ;
un mot en capitales n'est jamais touché ; la majuscule initiale est conservée.

| Confusion | Corrigée quand... |
|---|---|
| ce / se | « ce » après il, elle, on, ils, elles (« il ce lève ») ; « se » en début de phrase ou après une préposition devant « livre », « film », « soir »... |
| on / ont | « on » après ils, elles, ou après un nom pluriel et devant un participe ; « ont » devant un verbe au singulier (« ont y va ») |
| son / sont | « son » après ils, elles (même avec « ne ») ; « sont » devant un objet ou un parent (« sont portable », sauf après « ce », « ils », un pluriel) |
| ces / c'est / s'est | « ces » devant un, une, mon, à... ; « c'est » après il, elle, on devant un mot en -é ; « s'est » en début de phrase devant un, une, à |
| leur / leurs | « leur » devant un nom pluriel (singulier reconnu dans les listes, sauf après un pronom : « je leur dis ») ; « leurs » après un sujet |
| ça / sa | « sa » devant va, fait, suffit, me, te... ; « ça » devant mère, maison, famille... |
| et / est | « et » après il, elle, on devant un adjectif ou un mot en -é ; après « ce livre » devant un adjectif ; « est » entre deux adjectifs après « fait » ou « très » |
| peu / peut | « peu » après il, elle, on, ça ; « peut » après très, trop, assez, si, un, ou « a peut de » |
| la / là, d'où, a / à | « la » suivi d'une virgule après reste, suis, par... ; « n'est pas la aujourd'hui » ; « d'ou » ; « a » devant midi, après facile, rien, du travail, « dit »... |

Ajouts de listes : « attends », « rentre » et « joue » (et leurs formes) appellent « à » (« je t'attends a la gare »).

**Ce qui n'est volontairement pas fait.** Les règles a / à, ou / où, la / là et participes d'avant ne sont **pas** migrées dans la
table : elles fonctionnent et je ne peux pas relancer les tests ici ; la table accueille les nouvelles règles et les cas
qu'elles manquaient. Pas de ces / ses (le sens seul décide), pas de « Marie est Paul » (il faudrait reconnaître deux prénoms),
pas de « Passe par la. » (« par la fenêtre » est juste et la suite n'est pas encore connue), pas de participe après « de »
(« fini de travaillé »). Les traits d'union des inversions (« a-t-il », « est-ce ») sont ceux de la phase 1.

**Méthode.** Comme pour la phase 3, ni `kotlinc` ni Gradle : la table a d'abord été écrite et réglée dans un prototype Python du
même moteur, puis portée en Kotlin. Le prototype donne : les 12 familles d'homophones du banc corrigées, plus 53 phrases fautives
supplémentaires ; **0 phrase juste touchée** sur les 138 phrases du banc et sur 130 phrases difficiles écrites pour l'occasion
(« ce sont père et fils », « le grand et beau château », « ce qui est beau est cher », « je leur dis », « nous on a décidé »...).
Un faux positif trouvé et corrigé en chemin : « leur avis » devenait « leurs avis » (« avi » n'est pas un mot courant : le
singulier doit exister et ne pas être bien plus rare que le pluriel). Ces phrases sont dans `FrenchConfusionsTest` et dans
`sentences-ok.txt`.

**À faire au premier build :** lancer les tests de `core` ; relancer le banc ; comparer `contexte.*.ok` (doit monter) et
`phrases.changees` (ne doit pas monter ; si une des nouvelles phrases justes est modifiée, c'est une règle plus ancienne qui
la touche, à regarder dans le rapport) ; régénérer la référence avec `--write-baseline` quand le résultat est celui voulu.

### Phase 5 : cohérence bande de suggestions, annulation et habitudes (31/10/2026)

Nouveaux fichiers : `Autocorrection` (l'autocorrection d'un mot, en une fonction pure : dictionnaire, puis contexte français, puis
tournure habituelle, puis refus), `ContextualCorrection` (les corrections de contexte soumises aux habitudes, et la lecture qu'en fait
la bande). `SuggestionController.autocorrectionFor` n'est plus qu'un appel à `Autocorrection.correctedText` ; la bande de suggestions
lit les mêmes éléments.

- **Le mot en gras est celui qui sera appliqué.** Deux écarts existaient. (1) La bande ne montrait que la correction du dictionnaire et
  le participe : « ils on » n'affichait rien, puis l'espace changeait le mot en « ont ». Elle montre maintenant toute correction de
  contexte du mot en cours (a / à, homophones, participes) via `ContextualCorrection.lastWordFix`. (2) Les refus (une correction annulée
  deux fois) n'étaient lus que par l'autocorrection : la bande continuait d'afficher en gras une correction qui ne serait pas appliquée.
  `Dictionary.correctionFor` écarte maintenant une paire refusée quand on lui passe les habitudes, donc partout. La révision du mot
  précédent (« ces un » -> « c'est un ») change un autre mot que celui qu'on tape : elle n'est pas montrée dans la bande, qui ne
  montre alors rien. Test : `AutocorrectionCoherenceTest` tape des phrases mot à mot et compare, à chaque fin de mot, la bande et
  l'autocorrection.
- **Même mécanisme d'annulation.** Les corrections de contexte étaient déjà comptées par `HabitSignals` (le mot réellement changé, quel
  que soit son auteur) ; ce qui manquait est la lecture : la règle des deux annulations vaut maintenant pour le dictionnaire, le
  contexte et les tournures habituelles (`ContextualCorrectionTest`). Une correction qui change plusieurs mots à la fois (« est ce » ->
  « est-ce ») ne peut pas être comparée à une paire : elle reste appliquée telle quelle, comme avant.
- **Départage par les habitudes.** Une correction de contexte n'a qu'un candidat ; le départage compare donc « garder » et « changer » :
  si le mot tapé a suivi le mot précédent au moins 2 fois (paires et triplets appris), plus souvent que la correction, et que la
  correction n'est pas une paire acceptée, il est gardé (`HabitContext.keepsTyped`). L'usage seul ne compte pas : « on » est plus
  tapé que « ont » partout, cela ne prouve rien. Une paire acceptée passe toujours devant le contexte, comme pour le dictionnaire.
- **Ce qui ne change pas** : la bande continue d'afficher le dictionnaire avant le contexte quand les deux s'appliqueraient au même mot
  (rare : une faute de frappe qui est aussi un homophone) ; l'autocorrection, elle, applique le contexte sur le mot déjà corrigé.

**Changement visible à vérifier à la main** : la bande affiche désormais en gras des corrections qu'elle ne montrait pas, y compris
pendant la frappe (« il va a » -> « à » dès le « a »). C'était le but, mais c'est un changement d'allure de la bande à regarder sur
le Pixel 9.

**À faire au premier build** : lancer les tests de `core` (trois nouveaux fichiers) ; vérifier la latence de la bande (une analyse de
contexte de plus à chaque frappe, sur le fil de calcul, sur une fenêtre de texte courte) ; régénérer la référence du banc avec les phases
3 à 5 ensemble, car la phase 5 ne change pas les mesures du banc (il tape sans habitudes) et doit les laisser inchangées.


### Phase 6 : compteurs de debug et latence (01/11/2026)

Nouveaux fichiers (module `core`, logique pure) : `DecisionTrace` (ce que `Dictionary.correctionFor` a décidé pour un mot),
`AutocorrectStats` (les compteurs), `LatencyHistogram` (les durées). Côté application : `SuggestionController` crée les compteurs
**dans les builds debug seulement** (`BuildConfig.DEBUG` ; en release l'objet n'existe pas : ni coût, ni trace) et les écrit dans
logcat. Test instrumenté : `AutocorrectionLatencyTest`. **Aucun comportement ne change** : `Dictionary.correctionFor` et
`Autocorrection.correctedText` reçoivent un paramètre facultatif (`trace`, `stats`, null par défaut) et rendent le même résultat avec
ou sans (`AutocorrectStatsTest`, « poser les compteurs ne change jamais le résultat »). Le banc et sa référence sont inchangés.

**Jamais de texte.** Seulement des nombres et des noms de types (`NEIGHBOR`, `dico-recherche`...). Aucun mot tapé, corrigé ou de
contexte n'est gardé, pas même en mémoire ; le rapport est testé pour ne contenir aucun des mots tapés. Rien n'est écrit sur disque :
les compteurs repartent de zéro à chaque lancement du processus, comme ceux des habitudes.

#### Ce qui est compté

Lire dans logcat : `adb logcat -s SuggestionController`. Le rapport sort tous les 100 mots examinés et à la sortie de chaque champ.

| Ligne | Contenu |
|---|---|
| `Autocorrection : mots=... etapes-appliquees=... (dico-direct=... dico-recherche=... contexte=... tournure=...) refus-habitudes=... annulees=... recherche-3-erreurs=...` | mots examinés ; étapes de correction appliquées par source (un mot corrigé par le dictionnaire puis par le contexte compte 2) ; corrections écartées parce qu'annulées deux fois ; annulations ; fois où la recherche à trois erreurs a tourné |
| `Par type de faute (appliquees/refusees-marge/annulees) : SWAP=a/r/u NEIGHBOR=...` | pour chaque `FaultKind` de la recherche : corrigés / meilleur candidat refusé faute de marge / annulés |
| `Marges <TYPE> [<0.25\|<0.5\|<1\|<2\|<4\|<8\|>=8] appliquees=... refusees=...` | pour un type, la marge du meilleur candidat rangée en 7 seaux, côté appliquées et côté refusées (un type sans décision est omis) |
| `Latence <section> : n=... p50<=...us p95<=...us p99<=...us max=...us lentes(>=16ms)=...` | durée de l'autocorrection, de l'autocorrection avec recherche à trois erreurs, de la bande de suggestions (une section sans mesure est omise) |

Les centiles de latence sont des **bornes hautes à un facteur deux près** (seaux par puissances de deux) ; `max` est exact.

#### Comment ajuster un seuil à partir de ces chiffres

Les seuils sont dans `CorrectionConfidence.STANDARD`, un seul endroit. Un refus de marge n'a lieu que sous le seuil de son type, une
correction appliquée que dessus : les deux lignes de seaux sont donc de part et d'autre du seuil (SWAP : 0,75 tombe dans le seau
`<1`, THREE_EDITS : 6,0 dans `<8`).

- **Beaucoup de refus juste sous le seuil** d'un type (seau voisin) : le moteur laisse passer des fautes qu'il aurait probablement
  bien corrigées. Candidat à une baisse.
- **Des annulations qui se concentrent sur un type** (colonne `annulees`, comparée à `appliquees`) : le moteur corrige trop. Candidat à une hausse.
- **Règles de prudence.** Pas de décision sous une trentaine de cas par type. Un seul seuil à la fois. Avant d'adopter un
  changement, le rejouer sur le banc : `typos.*.wrong`, `valides.*.faux` et `phrases.justes.changees` ne doivent pas monter.
- **Limite à connaître.** Le clavier ne voit qu'une annulation par Retour arrière. Une mauvaise correction que l'utilisateur ne
  défait pas, ou qu'il retape à la main plus tard, n'est pas comptée ; et un refus ne dit pas si le mot était juste. Ces chiffres
  disent où regarder, pas quel seuil est le bon : c'est le banc qui tranche. L'annulation est attribuée à la dernière
  correction appliquée (une annulation tardive d'une correction plus ancienne est attribuée à tort).

Aucun seuil n'a été changé en phase 6 : il n'y a pas encore de données d'usage.

#### Latence : ce qui existe pour la vérifier sur le Pixel 9

Trois mesures complémentaires, de la plus proche de l'usage à la plus propre :

1. **Usage réel, build debug** : la ligne `Latence ...` de logcat. Le build debug n'a ni R8 ni profil : ses durées surestiment la release.
2. **Moteur seul, vrai dictionnaire, sur l'appareil** : `AutocorrectionLatencyTest` (`androidTest`). Quatre corpus fixes (mots
   justes, fautes de frappe, mots longs inconnus qui déclenchent la recherche à trois erreurs, phrases tapées mot par mot),
   échauffement puis 30 passes, rapport dans logcat (balise `AutocorrectionLatency`). Aucun budget n'est imposé (décision
   antérieure) : le test ne vérifie que ce qu'il a mesuré, les chiffres se comparent d'un lancement à l'autre.
   `./gradlew connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=fr.junade.taipo.AutocorrectionLatencyTest`
3. **Release, avec l'interface** : les sections de trace `Taipo.autocorrection` et `Taipo.suggestions` du module `macrobenchmark`
   (voir `docs/performance.md`). Le seul chemin que `typeSomeKeys` n'exerce pas de façon fiable est la recherche à trois
   erreurs (il faut un mot long inconnu) : c'est la raison du test 2 et de la section « avec recherche à 3 erreurs » du rapport.

| Mesure sur le Pixel 9 | p50 | p95 | p99 | max |
|---|---|---|---|---|
| mots justes | à mesurer | | | |
| fautes de frappe | à mesurer | | | |
| mots longs inconnus (3 erreurs) | à mesurer | | | |
| phrases mot par mot | à mesurer | | | |

**Ce qui n'a pas été fait : la mesure elle-même.** Ni appareil, ni `kotlinc`, ni Gradle dans l'environnement de développement :
rien de la phase 6 n'a été compilé ni exécuté, et aucune latence n'a été mesurée sur le Pixel 9. Le tableau ci-dessus est vide
pour cette raison. La section de trace de la recherche à trois erreurs n'a pas été ajoutée : le module `core` n'a pas accès à
`android.os.Trace` ; l'histogramme dédié (`autocorrection avec recherche à 3 erreurs`) la remplace.

**À faire au premier build** :
1. lancer les tests du module `core` (deux nouveaux fichiers : `LatencyHistogramTest`, `AutocorrectStatsTest`) ;
2. lancer le banc et vérifier que ses mesures sont **identiques** (la phase 6 n'y change rien) ;
3. lancer `AutocorrectionLatencyTest` sur le Pixel 9 et remplir le tableau ci-dessus ;
4. taper un moment dans une appli en build debug et lire les compteurs ; l'annulation d'une correction doit faire monter `annulees`.
   Les compteurs d'avant la phase 6 (habitudes) restent ceux de `docs/habitudes-correction.md`.
5. la référence du banc reste à régénérer pour les phases 3 à 5 (voir plus haut) : la phase 6 n'y touche pas.

### Référence régénérée (01/11/2026, phases 3 à 5)

Le banc a été lancé pour la première fois depuis les phases 3 à 5 et `AutocorrectBaselineTest` échouait comme prévu. Différences
relues avant d'enregistrer : fautes courantes bien corrigées 91,67 -> 91,6 %, non corrigées 3,54 -> 4,49 %, mal corrigées
4,79 -> 3,91 % ; fautes variées 92,5 -> 92,1 % (oubli 76,9 -> 75,6 %), mal corrigées 6,03 -> 5,4 % ; mots justes changés et phrases
justes changées : 0 ; contexte 67,97 -> 96,48 % ; mesures `longues.*` et `inconnus.*` ajoutées. Les baisses sont celles de la phase 3
(plus de prudence) ; la référence est enregistrée avec `--write-baseline`.

Même passage : `HabitContext.keepsTyped` comptait une paire et un triplet appris d'un seul passage pour 5 occurrences (le triplet est
pondéré par 4) et refusait la correction dès la première fois ; la preuve de contexte compte maintenant des occurrences (le plus
grand de la paire et du triplet), comme l'annonce « une seule fois ne prouve rien ».

## Anglais (05/11/2026)

Le banc sait mesurer l'anglais : `--lang=en` (clavier QWERTY, seuil de proposition 149, `CorrectionConfidence.ENGLISH`, règles de
contexte `EnglishConfusions`) ; `--lang=en-legacy` rejoue le moteur d'avant (aucune décision de déclenchement, aucun contexte).
Jeux : `tools/autocorrect-bench/en/sentences-ok.txt` (phrases justes, dont les pièges its / it's, their / there...) et
`en/context-cases.tsv` (une centaine de cas). La référence est `en/baseline.txt` ; `AutocorrectBaselineTest` la garde.

Ce que le moteur anglais reprend du fonctionnement de Gboard (décrit dans le rapport fourni, jamais son code) : un lexique de clavier
validé (et non toute la liste du corpus), une décision de déclenchement par type de faute (marge de score), une canonicalisation
propre à la langue (contractions sans apostrophe : « thats » -> « that's », « i » -> « I »), et des règles de contexte.

| Mesure (courants / variés) | avant (moteur et liste d'origine) | après |
|---|---|---|
| Fautes bien corrigées | 81,13 / 86,87 % | 93,22 / 92,53 % |
| Fautes non corrigées | 13,70 / 7,32 % | 3,87 / 3,22 % |
| Fautes mal corrigées | 5,17 / 5,82 % | 2,92 / 4,25 % |
| Mots longs à 3 erreurs rétablis | 0 / 0 % | 73,3 / 77,0 % |
| Cas de contexte réussis | 15,7 % | 95,5 % |
| Mots justes remplacés / phrases justes changées | 0 / 0 | 0 / 0 |

Quatre cas de contexte échouent encore, tous ambigus sans le mot suivant ou volontairement non couverts : « Its to early to tell »,
« rather walk then drive », « The screw is to lose », « Let the dog lose in the park ».

**Seuils testés et non retenus** : abaisser les seuils de marge de l'anglais aux valeurs du français (touche voisine et lettre oubliée
0,25, lettre en trop et substitution 0,5, deux erreurs 0,5) corrige 0,3 point de fautes en plus (93,22 -> 93,50 %) mais fait passer
les mauvaises corrections de 2,92 à 3,40 % : environ 1,5 mauvaise correction pour 1 bonne. Un réglage intermédiaire donne le même
rapport. Les seuils restent ceux de `CorrectionConfidence.ENGLISH`.

**Point à connaître** : le même banc, lancé sur le français avec le `fr.txt` enrichi du 04/11/2026, est un peu en dessous de la référence
du 01/11/2026 (fautes variées : doublon 92,0 -> 91,2 %, inversion 97,1 -> 95,2 % ; mots longs à 2 erreurs courants 90,0 -> 87,7 %, mal corrigés
7,3 -> 9,3 %). Le code de l'anglais n'y est pour rien (mêmes chiffres avec le code d'avant) : c'est l'enrichissement. `AutocorrectBaselineTest`
français échouera tant que la référence n'est pas relue ; elle n'a pas été régénérée ici.

## Espagnol (05/11/2026)

Même démarche que l'anglais : on s'inspire du fonctionnement d'un clavier du commerce (liste de mots validée, décision prudente, contexte), sans reprendre son code. Les lexiques de clavier fournis (`es_ES`, `es_419`, `es_MX`, `es_US`, 4 listes de mots sans fréquence) servent de VALIDATEUR, comme pour l'anglais ; leurs fichiers binaires ne sont pas dans le projet.

**Important : rien de ce qui suit n'a été compilé ni exécuté.** L'environnement de rédaction n'a ni Kotlin ni Gradle. Mesurées : les données (Python). Non mesurées : toute la partie Kotlin et le banc `--lang=es`. Les règles de contexte ont été vérifiées par un portage Python lisant la vraie table de `SpanishConfusions.kt` : 0 faux positif sur les 131 phrases justes, 70 des 81 cas ; les 11 autres dépendent du dictionnaire (accents, fautes de frappe) et attendent le banc.

### Ce qui a changé

1. **Dictionnaire** (`tools/clean_es_dictionary.py`, listes dans `docs/dictionnaire-es-2026-11-05/`) : 335 938 -> 147 805 mots. Retirés : 188 032 mots absents des lexiques (fautes de sous-titres, fusions, mots rares), dont 104 formes sans accent fréquentes (« despues », « habia », « senor ») que le clavier tenait pour justes ; 217 mots anglais fréquents (« the », « to ») passent à la fréquence 20 (valides, jamais proposés) ; 429 formes accentuées plausibles absentes des lexiques (« golpéalo », « olvídenlo ») sont gardées à 20. Aucune fréquence d'un mot de lexique n'est touchée. Mesure simulée (19 255 fautes de frappe sur un QWERTY avec Ñ) : part des fautes qui tombent sur un mot « valide », donc jamais corrigées : 17,2 % -> 9,8 %.
2. **Politique d'accents** (`AccentPolicy`) : la règle d'origine (« une forme sans accent est une faute si l'accentuée est 2 fois plus fréquente ») était calibrée sur le français. En espagnol elle aurait remplacé à la frappe environ 2 400 mots justes des listes (« esta » -> « está », « paso » -> « pasó », « cual », « quien »). Seuil porté à 10 pour l'espagnol (1 418 paires restent : « tambien », « aqui », « asi », « mas », « corazon »), avec « papa », « seria », « sabia » jamais corrigés. Le français garde exactement son comportement.
3. **Touche Ñ** : `KeyProximity` repliait « ñ » sur « n » (elle héritait des voisines de « n »). Elle est maintenant une touche à part (voisines : l, p, o, k...).
4. **Décision de déclenchement** : `CorrectionConfidence.SPANISH`, valeurs de départ (celles de l'anglais), **non calibrées** : à régler avec le banc.
5. **Flexions** : `InflectionRules.SPANISH` (s, et ces <- z). Pas de règle « es ».
6. **Contexte** (`SpanishConfusions`, ~90 règles) : interrogatifs après « ¿ » (¿como estas? -> ¿cómo estás?), exclamations, interrogatifs après un verbe de savoir, tu/tú, el/él, mi/mí, si/sí, se/sé, de/dé, aun/aún, a/ha, haber/a ver, echo/hecho, mots soudés. Le mot de tête « ¿ » / « ¡ » est géré par le moteur (`Word.leading`, condition `self`). Branché dans `SuggestionController` pour l'espagnol.

### Pour mesurer

    ./gradlew :core:test --tests '*Spanish*'
    ./gradlew :core:run --args="--lang=es --write-baseline"   # écrit tools/autocorrect-bench/es/baseline.txt

Le test `AutocorrectBaselineTest` espagnol est ignoré tant que `baseline.txt` n'existe pas. Régler ensuite les marges de `CorrectionConfidence.SPANISH` comme pour l'anglais.

### Non fait

Prédiction du mot suivant, « de el » -> « del » et « a el » -> « al » (le moteur ne remplace qu'un mot), accent selon la variante (es_MX / es_419 : seuls les lexiques les distinguent, pas les fréquences), conjugaisons par règles (les formes viennent des lexiques), « ¿ » automatique.


## Allemand, phase 0 : banc (06/11/2026)

Plan : `plan-autocorrection-allemand.md`. Cette phase ne change **aucun comportement** de l'app : elle ajoute le banc et ses jeux de test, pour
mesurer l'allemand avant les phases suivantes (nettoyage de `de.txt`, umlauts et ß, noms, composés, contexte, variante suisse).

**Rien n'a été compilé ni exécuté** (ni Kotlin ni Gradle dans l'environnement de rédaction) : le banc `--lang=de` et `baseline.txt` sont à produire chez toi.

### Ce qui est ajouté
- `AutocorrectBench.GERMAN` : QWERTZ simple, seuil de proposition 61 (41 depuis la phase 1), `CorrectionConfidence.NONE`, `AccentPolicy.FRENCH` (`GERMAN` depuis la phase 2),
  `InflectionRules.NONE`, aucun contexte : l'état actuel de l'allemand. `--lang=de` dans `main`, test `AutocorrectBaselineTest` allemand
  (ignoré tant que `tools/autocorrect-bench/de/baseline.txt` n'existe pas).
- Deux types de fautes de frappe **propres à l'allemand** (ignorés pour les autres langues : leurs références ne bougent pas) :
  `typos.<jeu>.ss-pour-eszett.ok` (Straße -> Strasse) et `typos.<jeu>.ae-oe-ue.ok` (für -> fuer). Le type « accent » couvre déjà u -> ü, o -> ö, a -> ä.
- `composes.rares.faux` / `composes.rares.restaure` : 1 500 mots justes que `de.txt` ne contient pas (surtout des composés), tapés tels quels ;
  `faux` = remplacés par un autre mot (doit baisser). Jeu : `tools/autocorrect-bench/de/valid-rare-words.txt`, produit par `tools/de_bench_data.py`
  à partir des lexiques de_DE / de_AT / de_CH (hors de l'app, comme validateur : c'est un jeu de test, pas une donnée livrée).
- Comparaison des mots justes : « ß » = « ss » (`benchFold`), sans effet sur les autres langues.
- `tools/autocorrect-bench/de/sentences-ok.txt` : 144 phrases justes avec pièges (das / dass, seid / seit, wir / wie, wurde / würde, ß, umlauts,
  composés, élisions « geht's », « hab's »). `context-cases.tsv` : 117 cas dans 12 catégories (umlaut, eszett, translit, nomen, vorname, seid-seit,
  wir-wie, wurde-würde, das-dass, mal-Mal, tageszeit, tippfehler). Textes écrits sans relecture par un germanophone (décision du 06/11/2026).
  Les cas `nomen` et `vorname` attendent le futur dictionnaire de noms et prénoms (pas de majuscule automatique par réglage).

### Contrôles faits (Python, sur les fichiers)
- Les mots des phrases justes sont tous dans `de.txt`, sauf `entkalkt`, `homeoffice`, « e » (E-Mail) et les formes en apostrophe (`geht's`, `gibt's`, `hab's`) :
  ces phrases peuvent donc légitimement apparaître comme « changées » dans la première référence.
- Tous les mots des phrases attendues des cas de contexte sont dans `de.txt`.
- Exposition des composés rares : sur les 1 500 mots, 98 (6,5 %) ont un mot de `de.txt` (fréquence >= 61) à une seule modification. C'est un
  ordre de grandeur de ce que `composes.rares.faux` peut atteindre à distance 1, pas sa valeur (qui dépend du score et des marges).

### Pour mesurer
    ./gradlew :core:run --args="--lang=de --write-baseline"   # écrit tools/autocorrect-bench/de/baseline.txt
Relire le rapport avant d'enregistrer la référence : les cas en échec sont les **objectifs** des phases suivantes.

### Phase 1 : nettoyage de `de.txt` (06/11/2026)

`tools/clean_de_dictionary.py` (lexiques de_DE, de_AT, de_BE ; de_CH non disponible) : `de.txt` passe de 240 489 à 117 170 mots, seuil de
proposition 61 -> 41 (`DictionaryLoader`, `AutocorrectBench.GERMAN`), 880 formes sans umlaut retirées, ancienne orthographe et OCR retirés,
mots anglais fréquents rétrogradés à 20, 636 composés rares sauvés à 20. Détail : `docs/dictionnaire-de-2026-11-06/`.
**Rien n'a été compilé ni exécuté** : relancer `./gradlew :core:run --args="--lang=de --write-baseline"` (et la comparer à une exécution sur
l'ancien `de.txt` si tu veux l'effet isolé). Attendu : `composes.rares.faux` à surveiller (des mots justes comme `dahinten` ou `idiotin`
ont été retirés), les fautes `ss-pour-eszett` et `ae-oe-ue` inchangées jusqu'à la phase 2, les fautes sans umlaut (`fur`) enfin non validées.

### Phase 2 : umlauts et ß (06/11/2026)

Fichiers : `WordForms` (repli : ß -> ss ; `transliterateGerman` : ä -> ae, ö -> oe, ü -> ue, ß -> ss), `AccentPolicy.GERMAN`, `Dictionary`
(index des transcriptions, rattachées au mot à umlaut), `DictionaryLoader.accentPolicyOf`, profil `GERMAN` du banc. Tests : `GermanAutocorrectionTest`,
`WordFormsGermanTest`.
- **Mot absent de la liste** : umlaut oublié (« uber » -> « über »), transcription (« fuer », « koennen », « Maedchen ») et « ss » pour ß
  (« Strasse » -> « Straße ») sont rétablis d'office, avant la recherche par distance (comme les accents français).
- **Mot présent dans la liste** : corrigé seulement si la forme à umlaut est au moins 50 fois plus fréquente (10 fois pour ß), sauf une table de
  mots justes (`ware`, `schone`, `hohle`, `masse`, `busse`, `massig`...). Les paires de deux mots justes (konnte / könnte, schon / schön, wurde / würde,
  wurdest / würdest) ne sont plus tranchées par l'accent seul : c'est le travail du contexte (phase 5). Seuils choisis sur les paires de la nouvelle `de.txt`
  (à 50 : 66 paires, dont 62 dont la forme sans umlaut est un « mot » des lexiques mais en pratique un oubli d'umlaut : uber, tur, gluck).
- **Transcription présente dans la liste** (« ueber » 156, « buero » 11) : traitée comme une forme dominée.
- **Limite connue** : « Strasse », « heiss », « fussball » sont des mots justes en Suisse ; ils sont corrigés vers ß pour tous les claviers jusqu'à la
  phase 6 (réglage de-CH). « grosser » -> « großer » même quand la phrase veut « größer » (le contexte départagera).

Mesures (banc `--lang=de`, vraie `de.txt` nettoyée ; avant = phase 1 seule) : fautes courantes bien corrigées 82,3 -> 95,6 % (mal corrigées 17,56 -> 4,39 %),
variées 89,2 -> 96,0 %, `ss-pour-eszett` 34,1 -> 96,8 %, `ae-oe-ue` 55,6 -> 99,5 %, phrases justes changées 1 -> 0 (« Er konnte » n'est plus changé en
« könnte »), cas de contexte 36,7 -> 56,4 % (eszett 15 -> 92 %, translit 19 -> 100 %). Un cas passait par chance et échoue maintenant (« Was wurdest du tun ? »,
wurde-würde : contexte, phase 5). `composes.rares.faux` inchangé (23,8 %) : phase 4. Français, anglais, espagnol : mesures identiques à celles d'avant la phase.
Compilation et banc faits hors Gradle avec le compilateur Kotlin de Gradle ; `tools/autocorrect-bench/de/baseline.txt` est écrit par ce moteur. Le module `app`
(`DictionaryLoader`) n'est pas compilé.

### Phase 3 : noms et prénoms (06/11/2026)

Décision du 06/11/2026 (D1) : **pas de majuscule automatique** par réglage ni par contexte. Le plan prévoyait un correcteur de contexte (3b) et un
réglage (3c) : ils ne sont **pas faits**. À la place, une liste de noms communs et de prénoms, comme pour le français (3a). Source des noms (D2) : fixée
quand on travaillera les dictionnaires ; en attendant, une liste de départ de 363 noms écrite à la main. Textes de test : pas de relecture germanophone (D3).

Fichiers : `tools/build_de_names.py` (construit `dictionaries/names/de.txt`, `--self-test`, `--check`), `tools/de-names/` (`vornamen.txt`, `nomen-seed.txt`,
`ambigu-ok.txt`), `Dictionary` (`properNameForm`, index des noms rares par longueur, transcription des noms à umlaut), `AccentPolicy.nounsKeepValidWords`,
test `GermanNounsTest`.
- **Résultat** : `names/de.txt` = 442 entrées (90 prénoms + 352 noms). « haus » -> « Haus », « hauss » -> « Haus », « krankenhauss » -> « Krankenhaus » ; un nom
  déjà bien écrit, en capitales ou dans le dictionnaire personnel n'est pas touché ; les annulations passent par le système d'habitudes existant.
- **Garde-fou propre à l'allemand** : un mot présent dans les listes n'est jamais remplacé par un nom pour son seul umlaut (« hohe » reste « hohe », jamais « Höhe »).
- **Vitesse** : les noms trop rares pour être candidats sont rangés par longueur (avant : parcours de toute la liste à chaque correction, acceptable pour 90 prénoms,
  pas pour des dizaines de milliers de noms).
- **Filtre par les lexiques** : 10 noms de départ retirés (Arm, Junge, Klasse, Kosten, Laden, Regen, Rücken, Schmerzen, Stimme, Weg : vrais mots en minuscules).
  Les lexiques contiennent aussi des premières parties de composé en minuscules (« kinder », « garten ») : 46 noms relus à la main passent malgré le filtre
  (`ambigu-ok.txt`). Accord brut avec l'oracle : 90,0 % (398 / 442), **sous l'objectif de 95 %** du plan, à cause de ces 46 : l'objectif se mesurera sur la liste du corpus.
- **Limite connue** : un nom dont la forme en minuscules est un verbe conjugué absent des lexiques (« ich frage ») ne se détecte pas par eux ; seul le corpus
  (part de majuscules >= 95 % hors début de phrase) le fera. La liste de départ évite ceux que je connais.
- **Attendu au banc** : `contexte.nomen.ok` 0 -> ~100 % (les 16 cas ; « hausaufgaben » est dans la liste), `contexte.vorname.ok` inchangé, `phrases.justes.changees` 0
  (vérifié en Python : aucun mot en minuscules des 144 phrases justes n'est dans la liste, depuis le retrait de « Recht »). **Non mesuré** : ni Kotlin ni Gradle ici ;
  à faire chez toi : `./gradlew :core:test` puis `./gradlew :core:run --args="--lang=de --write-baseline"`, relire la référence avant de l'enregistrer.
- **À faire côté app** : déposer le nouveau `names/de.txt` sur R2 (`dictionaries/names/de.txt`). Le module `app` n'a pas été modifié ni compilé.

**Extension de la liste de noms (07/11/2026)** : `names/de.txt` passe de 442 à 1 884 entrées (1 442 de plus : 1 161 noms communs, singuliers et pluriels courants, et 282 prénoms
allemands et internationaux). Choix à la main parmi les mots les plus fréquents de `de.txt` ; chaque forme est présente dans `de.txt`. Écartés : les noms dont la forme en
minuscules est aussi un verbe, un adjectif ou un adverbe courant (voir `dictionaries/SOURCES.txt`). Contrôles faits en Python : format (lettres seulement, majuscule initiale,
sans doublon), aucun mot en minuscules de `sentences-ok.txt` ni de `valid-rare-words.txt` n'est dans la liste, aucune entrée de l'ancienne liste perdue, `build_de_names.py --check` à jour.
**Non fait** : filtres « ambigu » et « verbe » (pas de lexique ici), banc et tests Kotlin non exécutés. À faire chez toi : `./gradlew :core:test`, puis le banc `--lang=de` et comparer à
`baseline.txt` avant de l'enregistrer (surveiller `phrases.justes.changees`, qui doit rester à 0 : un mot qui y bouge est un nom ambigu à retirer de `nomen-seed.txt`) ;
si tu relances `build_de_names.py --lexicon ...`, relire `dropped.txt` : des noms valides en première partie de composé (Garten, Kinder...) peuvent y figurer, à ajouter à `ambigu-ok.txt` ;
déposer `names/de.txt` sur R2 (`dictionaries/names/de.txt`).


### Phase 4 : mots composés (06/11/2026)

Fichiers : `CompoundRules` et `InflectionRules.GERMAN` (`InflectionRules.kt`), `Dictionary.isCompoundForm` / `splitsIntoKnownParts` / `compoundMergeFor`,
branchement dans `DictionaryLoader.inflectionsFor` et dans le profil `GERMAN` du banc, test `GermanCompoundsTest`.
- **Règle** : un mot absent des listes est juste s'il se découpe en au moins deux parties connues (>= 4 lettres, fréquence >= celle des candidats du dictionnaire,
  pas une faute dont la forme accentuée domine), reliées par une liaison parmi « », s, n, en, e, er, es ; **sauf** s'il est à une faute de frappe (distance 1) d'un
  mot fréquent : c'est le garde-fou. Un mot à chiffre ou apostrophe n'est jamais un composé.
- **Réglage** (portage Python, `de.txt` + les 1 501 composés rares du banc, fautes simulées sur mots courants et variés ; script jeté, non conservé) :
  | Paramètres (partie min, fréquence des parties, garde-fou) | Rares acceptés | Fausses acceptations (courants / variés) |
  |---|---|---|
  | découpeur seul, sans garde-fou (plan) | — | 4,9 % mesuré en version simple |
  | **4 lettres, fréquence 41, garde-fou distance 1 (retenu)** | **50,3 %** | **0,07 % / 1,17 %** |
  | 4 lettres, fréquence 200 | 35,3 % | 0,04 % / 1,07 % |
  | 5 lettres, fréquence 300 | 20,5 % | 0,00 % / 0,27 % |
  Sur des mots longs à 2 ou 3 fautes : 0,05 à 0,35 % de fausses acceptations. Un réglage plus strict accepte moins de composés rares pour un gain de précision
  faible : le réglage retenu garde la fréquence des candidats (41).
- **Attendu au banc** : `composes.rares.faux` 23,8 % -> nettement plus bas (la moitié des rares n'est plus touchée) ; `inconnus.*.faux` en baisse ; fautes non corrigées
  et `typos.*.wrong` à surveiller (hausse possible de `surMotValide`). **Non mesuré en Kotlin** (ni Kotlin ni Gradle ici).
- **Proposition de réunion** (« Haus tür » -> « Haustür ») : la logique est faite et testée (`Dictionary.compoundMergeFor`, jamais appliquée d'office) : les deux mots doivent
  être dans la liste de noms, la réunion être un mot des listes ou un composé valide. **Non branchée dans l'app** : la bande ne sait remplacer que le dernier mot
  (`ContextualCorrection.lastWordFix` écarte toute correction qui toucherait un autre mot), il faut un emplacement qui remplace « mot + espace + mot ».
  Limite connue : la liste de noms contient des prénoms, « Herr Thomas » pourrait être proposé en « Herrthomas ».

### Phase 5 : contexte allemand (06/11/2026)

Fichiers : `GermanConfusions.kt` (table de règles + `GermanContextCorrector`), extension du moteur `FrenchConfusions.fixWith` (voir plus bas), branchement dans
`ContextualCorrection.correctWithoutHabits` (DE), `SuggestionController.CONTEXTUAL_LANGUAGES` (DE) et le profil `GERMAN` du banc, test `GermanConfusionsTest`.
- **Extensions du moteur** (sans effet sur le français, l'anglais et l'espagnol, dont les règles n'utilisent aucune des deux) : `ConfusionRule.next2` (condition sur le deuxième mot
  suivant : la règle attend ce mot, `lookahead` = 2) et `ConfusionRule.afterComma` (le mot qui précède peut être suivi d'une virgule : « Ich weiß, das du... »). `fixWith` essaie
  maintenant les mots à rebours de 2, 1 puis 0 rang ; une règle ne s'applique qu'à `dernier mot - lookahead`, ce qui est exactement l'ancien comportement pour 0 et 1.
- **Familles** : seid / seit, wie -> wir, wurde(st/n/t) -> würde(st/n/t), das -> dass, mal -> Mal, morgen / abend / nacht / mittag -> majuscule, ihn <-> ihm (voir l'en-tête de
  `GermanConfusions` pour les contextes exacts et ce qui est volontairement non couvert).
- **Mesure** (simulateur Python du moteur, mêmes règles que le Kotlin généré ; script jeté, non conservé) : 144 phrases justes du banc et 80 phrases justes pièges écrites pour
  ce test (« Wie sind die Preise ? », « Ich wurde gefragt », « Das Buch, das er liest », « Ihr seid drei Brüder »...) : **0 changée**. Cas de contexte du banc :
  seid-seit 6/7, wir-wie 3/7, wurde-würde 4/6, das-dass 6/6, mal-Mal 4/4, tageszeit 5/5 (avant : 0, 0, 0, 16,67, 25, 20 %).
- **Cas laissés en échec exprès** : « Seit ihr schon fertig ? » (« Seit ihr hier wohnt » est juste), « waren wie im Kino » et « essen wie zu Hause » (« wie » comparatif juste),
  « Wie gehen jetzt nach Hause » et « Wie können morgen kommen » (« Wie gehen jetzt die Geschäfte ? » est juste), « ich wurde das nie tun » (« Ihm wurde das nie gesagt » est juste),
  « wurden gern früher gehen » (« wurden gern früher geholt » est juste). Même principe qu'en français : une règle dont le contexte reste possible dans une phrase juste est retirée.
- **Non mesuré en Kotlin** (ni Kotlin ni Gradle ici) : `./gradlew :core:test`, puis le banc, avant de régénérer `baseline.txt`. Le banc devrait montrer `contexte.total.ok` en hausse nette,
  `phrases.justes.changees` à 0, et les cas français / anglais / espagnol inchangés (tests `FrenchConfusionsTest`, etc., à relancer pour le moteur étendu).
- **Pas fait (plan)** : konnte / könnte et hatte / hätte (promesse écartée dès le plan), ihnen, dass -> das, « Seit ihr » en début de phrase.

### Phase 6 : variantes pays (06/11/2026)

Fichiers : `GermanVariants.kt` (`usesSwissSpelling`, `swissFrequencies`, `swissNames`), `DictionaryLoader.load` / `swissSpelling`, formes « weiss », « weisst » et « bloss »
dans les listes de `GermanConfusions` (das -> dass et seid -> seit), test `GermanVariantsTest`.
- **de-CH** : pas de « ß » (0 sur environ 149 000 entrées des lexiques suisses). Quand la langue du clavier est l'allemand **et** que la région du système est la Suisse ou le
  Liechtenstein, le chargeur remplace tous les « ß » par « ss » dans la liste de fréquence (les formes qui se rejoignent, « masse » et « maße », additionnent leurs fréquences)
  et dans la liste de noms. « strasse » devient un mot juste au lieu d'être rétabli en « straße ». Aucun autre changement : umlauts, composés et contexte sont les mêmes.
- **de-AT** : rien, comme prévu. Les 50 000 mots propres au lexique autrichien sont surtout des composés ordinaires, déjà acceptés par la phase 4. À faire relire par un Autrichien.
- **Limites** : la région est lue au chargement du dictionnaire (mis en cache par langue) ; un changement de région du système ne prend effet qu'au rechargement (redémarrage du
  clavier ou `DictionaryLoader.evict`). Ce n'est pas un réglage dans l'app : c'est la région du système, comme le plan le demandait. La disposition clavier n'est pas touchée (le
  « ß » reste en appui long sur « s » aussi en Suisse ; à retirer à part si tu veux).
- **Non mesuré en Kotlin** (ni Kotlin ni Gradle ici) : `./gradlew :core:test`. Pas de banc suisse : le banc `de` mesure l'allemand d'Allemagne.

### Phase 4 (suite) : réunion de deux noms dans la bande (06/11/2026)

Fichiers : `WordSuggestion.Kind.COMPOUND`, `WordText.wordBeforeSingleSpace`, `SuggestionController.compoundSuggestion` / `withCompound`,
`TaipoIme.insertSuggestedCompound` (champ) et la branche `COMPOUND` de `onPromptWordSuggestionTapped` (prompt), tests dans `GermanCompoundsTest`.
- **Comportement** : en allemand, quand on tape un nom juste après un autre nom séparé par une seule espace (« Haus tür »), la bande met dans son **dernier** emplacement
  le composé (« Haustür », avec majuscule). Toucher cet emplacement efface les deux mots et l'espace entre eux, écrit le composé suivi d'une espace, et se défait comme une
  autre suggestion (`recordUndoEdit`). Jamais appliqué à l'espace ni en gras : seulement si on le touche.
- **Quand il apparaît** : tant que le second mot est en cours de frappe, curseur à la fin du mot (pas en mode « curseur posé sur un mot »). Il **disparaît dès l'espace** qui suit
  le second mot : il faut le toucher avant. Choix de départ, le plus simple ; on pourrait le garder après l'espace si ça gêne.
- **Si une adresse e-mail est aussi proposée**, elle prend le dernier emplacement (comme pour les mots) : le composé n'apparaît pas à ce moment-là.
- **Non essayé** : ni compilé ni lancé sur un téléphone (pas de Kotlin ni Android ici). À vérifier à la main : taper « Haus tür », voir « Haustür » à droite, le toucher, puis Supprimer
  pour revenir à « Haus tür » ; même chose dans le prompt.


**Banc allemand et majuscule des noms (07/11/2026)** : avec la liste de noms étendue, « haus » est corrigé en « Haus » (voulu). Le banc comptait cela comme une mauvaise correction
(`typos.*.wrong` et `longues.*.wrong` en hausse, `.ok` en baisse). `AutocorrectBench.sameWord` accepte désormais, en allemand seulement, un résultat qui ne diffère du mot attendu que par
la casse. Le code du moteur n'a pas changé. Le français est inchangé : son écart avec la référence est celui décrit plus haut (enrichissement de `fr.txt` du 04/11/2026), à relire
puis à régénérer avec `--write-baseline`.

**CI rouge du 07/11/2026 : « ss » pour « ß » et références régénérées** : `AutocorrectBaselineTest` échouait en allemand et en français.
- Allemand, vraie régression (`typos.*.ss-pour-eszett.ok` 96,8 -> 93,2 et 97,6 -> 88,8). Deux causes dans `Dictionary` :
  `isCompoundForm` passait avant `accentRestoration`, donc « grosszügig » était accepté comme « gross » + « zügig » au lieu de devenir « großzügig »
  (idem « gewissermassen », « grosseltern »). Un mot des listes qui ne diffère du mot tapé que par les accents, l'umlaut ou ß l'emporte maintenant
  sur le découpage. Et `accentRestoration` ignorait l'umlaut déjà tapé (« grösser » -> « großer », plus fréquent). Il garde maintenant les formes
  qui contiennent les accents tapés, quand il y en a (`keepsTypedAccents`). Résultat : ss-pour-eszett à 99,9 / 99,2. Rien ne change en fr, en et es.
- Allemand, compromis gardé : `longues.*.deux.ok` perd un cas sur 300 (« komandaten » accepté comme « koma » + « daten »). Chercher les composés
  à distance 2 le récupère, mais fait monter `inconnus.varies.faux` (81,67 -> 82,67) : on n'a pas fait ce changement.
- Les deux références sont régénérées avec `--write-baseline`. L'allemande datait d'avant les phases 4 et 5 (`contexte.total.ok` 56,41 -> 90,6) ;
  la française prend en compte l'enrichissement de `fr.txt` du 04/11/2026 (voir plus haut).
- À noter : `valides.*.restaure` (non contrôlé) passe de 0,16 à 7,94 en allemand. C'est la majuscule des noms (« haus » -> « Haus ») sur les mots justes.

**Allemand sans élision (07/11/2026)** : l'allemand utilisait `CorrectionConfidence.NONE`, qui garde la restauration d'élision du français
(« danne » -> « d'anne », « sins » -> « s'ins », « leiner » -> « l'einer »). Nouveau profil `CorrectionConfidence.GERMAN` = `NONE` sans élision,
utilisé par `DictionaryLoader` et le banc. Banc : `typos.courants.wrong` 3,88 -> 3,64, `contexte.tippfehler.ok` 86,67 -> 93,33, aucune mesure en baisse ;
référence `de/baseline.txt` régénérée. L'italien garde ses élisions ; le portugais et le néerlandais restent sur `NONE` (non mesurés).

**Feuille de route fr/en (07/11/2026)** : bigrammes livrés, score unique, protection des mots inconnus et complétion tolérante aux
fautes, avec un banc sur phrases réelles (`heldout.*`, `completion.*`). Détail, mesures et suites dans `docs/autocorrection-roadmap.md`.
Le banc lit `dictionaries/bigrams/<code>.txt` s'il existe ; les références fr et en sont régénérées.

**Italien, portugais, néerlandais (07/11/2026)** : profils `--lang=it`, `--lang=pt`, `--lang=nl` (et `-legacy` pour l'état d'avant), jeux
`tools/autocorrect-bench/{it,pt,nl}/` (phrases justes, cas de contexte, références). Détail dans `docs/autocorrection-roadmap.md`.

## Polonais, roumain, tchèque, hongrois, suédois, danois, norvégien, finnois (12/11/2026)
Profils `--lang=pl|ro|cs|hu|sv|da|nb|fi` (`AutocorrectBench.ADDED`) : clavier de la langue (QWERTY, QWERTZ ou QWERTY nordique à 11 touches),
seuil de proposition de `DictionaryLoader`, politique d'accents de la langue, aucune règle de contexte ni de flexion. Jeux : phrases justes
écrites pour le banc (`tools/autocorrect-bench/<code>/sentences-ok.txt`, 25 par langue, à faire relire), aucun cas de contexte, phrases
Tatoeba mises de côté (`heldout/<code>.txt`).

Choix du réglage de décision (comparaison `AutocorrectBench.withConfidence`) : `LATIN` (celui du portugais et du néerlandais) donne partout
le moins de mauvaises corrections sur les phrases réelles, à 0,5 point près des réglages plus agressifs pour les bonnes corrections ;
`ENGLISH` donne les mêmes chiffres, `STANDARD` (français) et `NONE` corrigent un peu plus mais se trompent plus. Gardé : `LATIN`.

| | fautes courantes ok / mal corrigées | phrases réelles ok / mal corrigées | mots justes changés |
|---|---|---|---|
| pl | 95,83 / 2,47 | 97,33 / 1,76 | 0 |
| ro | 92,13 / 5,00 | 96,61 / 1,90 | 0 |
| cs | 93,68 / 4,00 | 94,95 / 3,38 | 0 |
| hu | 95,70 / 2,67 | 95,99 / 2,80 | 0,03 % |
| sv | 93,27 / 4,20 | 93,82 / 4,73 | 0 |
| da | 93,27 / 3,88 | 95,91 / 2,63 | 0 |
| nb | 92,63 / 4,03 | 94,68 / 3,44 | 0 |
| fi | 95,23 / 2,75 | 97,03 / 2,01 | 0,05 % |

Références écrites (`tools/autocorrect-bench/<code>/baseline.txt`) et vérifiées par `AutocorrectBaselineTest`. Piste suivante : règles de
contexte par langue (à écrire avec des locuteurs natifs), en commençant par le roumain (le plus de mauvaises corrections).


## Accent léger dans les fautes à plusieurs erreurs (29/11/2026)

Signalé : « onserer » n'était pas corrigé en « insérer » (o pour i, accent oublié). L'accent oublié coûtait autant qu'une touche
voisine (2) : « insérer » était à égalité de coût avec des mots plus fréquents à deux touches voisines, et la marge restait sous le
seuil. Désormais, pour un candidat à deux erreurs ou plus, un accent oublié ou mal mis coûte 1 (`Dictionary.accentAwareCost`), dans
les langues où l'accent se met par appui long (`AccentPolicy.lightAccentSlips` : français et anglais, espagnol, portugais, italien,
allemand).

Essais écartés : le même coût de 1 appliqué aussi aux fautes simples fait reculer toutes les langues (les mots accentués passent
devant les lettres oubliées, `typos.courants.oubli.ok` fr 79,1 -> 77,6) ; appliqué aux langues nordiques (å, ä, ö, æ, ø ont leur
touche), il fait reculer le suédois, le finnois et le norvégien.

| Mesure | avant | après |
|---|---|---|
| `accentfaute.courants.ok` fr / es / pt / de | 45,1 / 34,9 / 51,4 / 49,1 | 56,7 / 45,5 / 57,4 / 54,2 |
| `accentfaute.varies.ok` fr / es / pt / de | 51,7 / 49,6 / 61,0 / 71,0 | 68,5 / 68,9 / 75,9 / 77,1 |
| `accentfaute.courants.wrong` fr | 36,5 | 31,7 |
| `longues.varies.trois.wrong` fr | 14,67 | 15,67 |
| `longues.courants.deux.wrong` fr | 6,67 | 7,0 |
| `inconnus.courants.faux` fr | 74,33 | 74,67 |

Phrases justes et cas de contexte inchangés. Références régénérées : fr, en, es, de, pt (l'anglais et l'espagnol avaient aussi
des gains antérieurs non enregistrés).

## Habitudes plafonnées et inversion avec accent (29/11/2026)

Signalé : « quo » corrigé en « que » au lieu de « qui », « en peice » en « en place » au lieu de « en pièce ». Le contexte appris
(1e5 par unité de ln) et l'usage (1e3) écrasaient la plausibilité au clavier, et, depuis le score unique (point 2), même la
distance : avec 800 « que » tapés, « quo » -> « que » (o et e éloignés) gagnait avec une marge de 960. Désormais (`CandidateScore`),
une paire acceptée garde son poids ; le contexte vaut 9 à 10,5 et l'usage 5 à 7, en tout moins que l'écart entre une touche voisine
et une touche éloignée (20). Une inversion avec un accent oublié (« peice » / « pièce ») reçoit le bonus d'inversion.

Banc (sans habitudes) : seul `accentfaute` bouge, fr 56,7 -> 57,0 (courants) et 68,5 -> 69,4 (variés), gains semblables en pt et
de ; es `accentfaute.courants.wrong` 48,1 -> 48,2 (référence es régénérée). Habitudes : `HabitPlausibilityTest`.

## Bande, complétion et mot suivant : suites du comparatif avec Gboard (03/12/2026)

Le banc français rejoué sur Gboard (téléphone réel, mêmes cas) montrait que Gboard corrige moins que Taipo mais rattrape mieux par
sa bande : quand il ne corrige pas, le bon mot est au centre de sa bande 8 fois sur 10 ; Taipo ne montrait que des complétions du
début tapé (« nouss » -> pousse, pousser, poussé). Il complétait aussi plus tôt (2 lettres en médiane contre 4) et proposait un mot
suivant sans rien avoir appris. Changements :

- **Lettre en trop après un s, x ou z** (`InflectionRule`) : « nouss », « danss », « moinss » étaient lus comme des pluriels de mots
  connus, donc jamais corrigés. Un mot terminé par s, x ou z ne prend plus de « s » ni de « x » de pluriel, et le pluriel en « x » du
  français ne suit que « au », « eu », « ou », « œu » (« avecx » n'est plus un pluriel). Corrige aussi « detailss » -> « détailss ».
  Test modifié : `InflectionRulesTest` lisait « less » comme « les » + « s ».
- **Correction proposée** (`Dictionary.correctionOrProposalFor`) : quand la décision de déclenchement écarte le meilleur candidat
  (marge trop faible, mot court à deux erreurs sans contexte, nom propre probable), il est montré au centre de la bande en simple
  suggestion, à toucher, comme le participe non automatique. Rien ne change à l'espace.
- **Candidat suivant** : à côté d'une correction appliquée d'un mot qui ne commence aucun mot connu, la case de droite montre le
  candidat suivant (« soint » -> [soint, **sont**, soient]) au lieu d'une complétion du mot fautif.
- **Arbitrage** (`DictionarySuggestions.SWAP_MARGIN`) : la correction proposée et le candidat suivant ne prennent la place d'une
  complétion que s'ils sont au moins e fois plus probables qu'elle après le mot précédent (ln fréquence + bigrammes). Sans cette avance,
  la complétion malgré une faute au début reculait en suédois, danois, norvégien et anglais (un mot encore en cours de frappe perdait sa
  complétion).
- **Complétions selon le mot précédent** (`Dictionary.contextualCompletions`) : les 40 complétions les plus fréquentes sont reclassées
  par ln(fréquence) + bonus des bigrammes livrés. « J'ai ap » propose « appris » avant « après ».
- **Mot suivant sans habitudes** (`Dictionary.predictionsAfter`, `NextWordSlots`) : après une espace, les emplacements que les
  habitudes laissent libres reçoivent les mots qui suivent le plus souvent le mot précédent d'après les bigrammes (parmi les 3 000 mots
  les plus fréquents, au moins 2 paires vues). Rien n'est appris : proposé aussi en navigation privée, comme les complétions. Calculé
  hors du thread principal (0,8 ms par appel sur un Mac), gardé pour les 64 derniers contextes.

Banc avant -> après (références régénérées pour les 15 langues ; celles du danois, du norvégien, du suédois, du finnois et du portugais
n'avaient pas enregistré des gains antérieurs de develop) :

| Mesure | fr | en | es | pt | it | sv | da | nb |
|---|---|---|---|---|---|---|---|---|
| `typos.courants.ok` | 93,34 -> 94,50 | 93,12 -> 93,63 | 93,33 -> 93,95 | 93,80 -> 94,57 | = | = | = | = |
| `typos.courants.doublon.ok` | 90,7 -> 96,5 | 92,5 -> 95,3 | 94,2 -> 97,3 | 92,9 -> 97,0 | = | = | = | = |
| `heldout.fautes.ok` | 93,68 -> 94,93 | 95,19 -> 95,49 | – | 95,82 -> 96,39 | = | = | = | = |
| `bande.typos.courants.rattrapage.ok` | 35,8 -> 47,3 | 29,1 -> 44,8 | 35,5 -> 51,2 | 36,8 -> 57,1 | 36,5 -> 49,4 | 37,9 -> 47,1 | 32,2 -> 47,2 | 29,1 -> 49,5 |
| `bande.fautes.rattrapage.ok` | 23,7 -> 33,9 | 22,7 -> 42,8 | – | 27,1 -> 47,4 | 37,1 -> 55,1 | 15,0 -> 41,8 | 20,5 -> 42,4 | 29,2 -> 52,1 |
| `completion.frappesEconomisees.ok` | 43,4 -> 61,0 | 47,0 -> 60,4 | – | 41,4 -> 56,7 | 43,8 -> 60,3 | 44,1 -> 54,5 | 45,9 -> 55,4 | 41,2 -> 47,1 |
| `completion.fautes.ok` | 87,5 -> 90,6 | 93,85 -> 93,85 | – | 86,1 -> 88,6 | 90,3 -> 92,8 | 85,2 -> 86,1 | 80,2 -> 82,6 | 73,4 -> 74,1 |
| `prediction.motSuivant.ok` | 0 -> 4,0 | 0 -> 3,3 | – | 0 -> 3,4 | 0 -> 6,0 | 0 -> 5,5 | 0 -> 3,0 | 0 -> 2,2 |

Les autres langues gagnent de même (complétion pl 34 -> 44 %, fi 33 -> 41 %, ro 42 -> 50 % ; rattrapage de la bande +9 à +28
points). Mots justes, phrases justes et cas de contexte inchangés dans toutes les langues. Seul recul : `accentfaute.varies.wrong` en
anglais, 85,2 -> 85,3 (un cas sur 1 000 : un mot terminé par « ss » n'est plus pris pour un pluriel valide et reçoit une correction).

Non fait : préférer la forme accentuée quand un accent oublié s'ajoute à une faute (« paarle » : « parle » ou « parlé » ?), ambigu sans
la phrase ; la position du doigt sur la touche (Gboard corrige 41 % des mots isolés avec des appuis réalistes, 26 % au centre exact),
qui demande de transmettre les coordonnées de l'appui au correcteur.

## Position des appuis, comme Gboard (04/12/2026)

Les zones de frappe adaptatives (agrandir la zone des lettres probables) sont retirées : chaque touche garde sa zone fixe. À la place,
comme Gboard, le clavier retient où le doigt est tombé dans chaque touche (`KeyboardView.lastKeyTouch`, `TouchTrail`) et l'autocorrection
en tient compte (`TypedTouches`, `KeyProximity.touchPenalty`) :

- l'appui est un écart au centre de la touche saisie, horizontal et vertical, en largeurs de touche ; la hauteur d'une rangée (même
  unité) place les rangées de la disposition réelle les unes par rapport aux autres (rangée de chiffres comprise) ;
- pour chaque lettre qu'un candidat remplace, l'écart de log-vraisemblance entre sa touche et la touche saisie, avec un nuage d'appui
  gaussien de même écart-type dans les deux directions (`KeyProximity.TOUCH_SIGMA` = 0,5 largeur de touche), est retranché du score
  (`CandidateScore.TOUCH` = 1, l'unité de la fréquence). Un appui au bord de « e », côté « r », rend « r » presque gratuit ; vers le bas,
  c'est « d » ; en plein centre, tout remplacement de « e » coûte ;
- les lettres oubliées, en trop ou inversées ne changent pas (le coût d'édition les juge déjà) ; sans position (bulle, collage, mot
  glissé, mot changé autrement que par la frappe), rien ne change. Une lettre qui a sa touche (å, ö, ñ) garde son centre.

Banc : nouvelle mesure `frappe.*` (voir le tableau). Les appuis simulés ont un écart-type de 0,25 largeur de touche dans les deux
directions, et des rangées 1,25 fois plus hautes que les touches ne sont larges (Taipo sur un téléphone de 411 dp). Toutes les autres
mesures sont identiques à la référence précédente, dans les 15 langues.

| Langue | `frappe.courants.ok` sans → avec position | `.wrong` | `frappe.varies.ok` | `.wrong` |
|---|---|---|---|---|
| fr | 89,75 → 90,30 | 4,60 → 4,80 | 91,80 → 92,85 | 5,35 → 5,05 |
| en | 89,25 → 89,65 | 4,70 → 4,65 | 90,05 → 91,55 | 5,05 → 4,05 |
| es | 91,30 → 91,95 | 4,90 → 5,15 | 91,15 → 92,70 | 5,25 → 4,60 |
| de | 91,60 → 92,10 | 6,95 → 6,45 | 93,10 → 93,70 | 4,05 → 3,45 |
| it | 91,10 → 92,80 | 4,25 → 3,30 | 92,80 → 94,65 | 3,90 → 2,80 |
| pt | 89,85 → 90,70 | 3,80 → 3,55 | 92,75 → 93,65 | 4,10 → 3,70 |
| nl | 91,10 → 91,95 | 4,40 → 4,15 | 92,45 → 93,70 | 3,95 → 3,90 |
| pl | 94,60 → 95,15 | 2,20 → 2,25 | 93,50 → 94,90 | 3,00 → 2,50 |
| ro | 86,95 → 88,05 | 7,35 → 7,55 | 88,75 → 90,35 | 6,30 → 6,25 |
| cs | 91,95 → 92,60 | 4,05 → 4,00 | 93,40 → 94,30 | 3,20 → 3,15 |
| hu | 93,35 → 94,30 | 3,25 → 3,20 | 93,75 → 94,70 | 2,55 → 2,40 |
| sv | 89,65 → 91,20 | 5,00 → 4,70 | 89,60 → 92,00 | 5,55 → 4,25 |
| da | 88,15 → 88,50 | 4,65 → 4,65 | 89,10 → 90,80 | 5,45 → 4,95 |
| nb | 87,60 → 88,50 | 5,90 → 5,70 | 89,65 → 90,95 | 5,75 → 5,10 |
| fi | 90,55 → 91,65 | 3,90 → 3,80 | 92,15 → 93,85 | 3,75 → 2,85 |

Gain partout sur les bonnes corrections (+0,4 à +2,4 points). Les mauvaises corrections baissent presque partout ; elles montent un peu
sur les mots courants en français, espagnol, polonais et roumain (+0,05 à +0,25 point) : des mots que la position fait corriger au lieu de
les laisser, pas toujours vers le bon.

Réglage de l'écart-type du modèle (français, 4 000 mots par jeu) : 0,25 dégrade (`courants.wrong` 4,75 → 6,05), 0,35 est neutre, 0,5 et
0,8 gagnent ; 0,5 retenu (meilleur sur les mots variés). L'écart-type et le poids du score sont un seul et même réglage.

Réglage : toujours active en release. Dans le build debug, l'interrupteur « Position dans la touche (debug) » (Paramètres du clavier >
Saisie intelligente, actif par défaut) la coupe pour comparer les deux autocorrections à l'usage
(`KeyboardPreferences.isTouchPositionEnabled`).

Limites : les appuis simulés sont sans biais (le vrai pouce tombe souvent un peu bas ou de côté) ; un appui hors des rangées de lettres est
ramené à la rangée la plus proche (pas d'espace ni de rangée de chiffres simulées) ; un appui sur Maj ou Effacer compte pour la lettre la
plus proche. À valider sur appareil.

## Frappe en marchant, étape 1 : chiffres de départ (18/12/2026)

Étape 1 du plan « nouveau moteur d'autocorrection pour la frappe en marchant » (`docs/plan-autocorrection-frappe-en-marchant.md`) :
mesurer ce que le moteur rate quand on tape en marchant, d'une main, **sans rien changer au moteur**. Nouvelles mesures (voir le tableau
du début) : `marche.deux.*`, `marche.frappe.*`, `accentfaute.deux.*`, `marche.espace.*`, `marche.cas.*`. Toutes tournent dans les 15 langues,
avec la disposition d'origine de chaque langue (AZERTY en français ; QWERTZ en de, cs, hu ; QWERTY nordique en sv, da, nb, fi ; QWERTY
avec Ñ en espagnol ; QWERTY sinon). Graines fixes, distinctes de celles des mesures existantes : **toutes les mesures déjà en référence
sont identiques**, dans les 15 langues (vérifié valeur par valeur ; les références n'ont reçu que des lignes ajoutées).

Choix de la simulation :

- **Touche voisine ratée** (`marche.deux`, `accentfaute.deux`) : une voisine de la lettre visée (`KeyProximity.neighborsOf`), tirée avec le
  poids d'un appui gaussien d'écart-type 0,4 largeur de touche (celui de `marche.frappe`) centré sur la touche visée, rangées 1,25 fois
  plus hautes que larges. Une voisine de la même rangée est donc 6 à 12 fois plus probable qu'une voisine de la rangée d'à côté.
- **Lettres voisines de l'espace** (`marche.espace.lettre`) : lues dans la géométrie, jamais une liste fixe. Le banc ajoute sous les
  rangées de lettres la rangée du bas de Taipo (`KeyboardLayout.punctuationRowWith` : ?123, virgule, emoji, espace de 4,06 unités, point,
  Entrée) et garde les lettres que `KeyProximity.isNextToSpace` déclare voisines de l'espace. Poids : la largeur de touche au-dessus de la
  barre, au moins 0,25. AZERTY : c, v, b, n (1), x (0,25). QWERTY et QWERTZ : c, v, b (1), n (0,96), x et m (0,25). Nordique (11 touches,
  espace plus large) : c, v, b, n (1), x (0,60), m (0,46). La virgule n'est pas voisine de l'espace (l'emoji les sépare), et l'apostrophe
  AZERTY, qui l'effleure, n'est pas une lettre : aucune n'est tirée.
- **Paires de mots** (`marche.espace`) : deux mots consécutifs connus du dictionnaire, tirés des phrases mises de côté
  (`heldout/<code>.txt`). **L'allemand et l'espagnol n'en ont pas** (pas de bigrammes, donc pas de phrases mises de côté) : leurs paires
  viennent de leurs phrases justes (648 paires en allemand, 462 en espagnol, contre 1 453 à 13 346 ailleurs). Corrigé avec le mot qui
  précède la paire, sans position des appuis.
- **Accent oublié** (`accentfaute.deux`) : un caractère qui a sa propre touche (å, ä, ö, æ, ø en nordique, ñ en espagnol) est une lettre,
  pas un accent, et n'est pas retiré. Le finnois n'a donc aucun mot à tirer (ses ä et ö ont leur touche, pas d'apostrophe) : pas de mesure.
  Les mots trop courts une fois tapés sans accent ni apostrophe (moins de 4 lettres, comme « n'ai » tapé « bqi ») sont écartés : avec
  deux lettres fausses sur trois, aucun clavier ne retrouve le mot.
- **Cas fixes** : fr, en, de, es, it, une vingtaine chacun. Phrases justes ajoutées (mots en n, b, v, c) : 8 en français, 6 en en, de,
  es, it. Aucune n'est changée aujourd'hui (`phrases.justes.changees` reste à 0 partout).

### Chiffres de départ (moteur actuel, en %)

Deux fautes dans un mot court, et frappe imprécise :

| Langue | `marche.deux.courants` ok / wrong | `marche.deux.varies` | dont 3-4 lettres (courants) | 5 lettres | 6-7 lettres | `marche.frappe.courants` sans → avec position (ok) | `.wrong` avec position |
|---|---|---|---|---|---|---|---|
| fr | 29,9 / 40,4 | 45,9 / 31,2 | 4,7 / 57,0 | 29,4 / 36,5 | 62,0 / 22,2 | 62,8 → 62,7 | 15,1 |
| en | 24,9 / 43,9 | 40,5 / 30,9 | 5,1 / 57,9 | 33,8 / 35,0 | 65,2 / 17,4 | 59,9 → 59,6 | 17,0 |
| es | 43,0 / 38,8 | 50,6 / 33,8 | 19,3 / 54,2 | 40,9 / 41,9 | 66,0 / 22,7 | 66,0 → 66,3 | 16,0 |
| de | 35,2 / 55,6 | 50,6 / 45,8 | 16,2 / 68,2 | 40,7 / 53,7 | 65,8 / 34,0 | 60,0 → 59,5 | 21,1 |
| it | 33,6 / 36,0 | 45,2 / 26,9 | 3,1 / 58,9 | 25,6 / 36,5 | 63,4 / 16,7 | 62,9 → 63,5 | 15,2 |
| pt | 29,4 / 35,7 | 44,8 / 27,5 | 3,4 / 53,1 | 31,6 / 32,3 | 61,4 / 15,9 | 62,8 → 62,5 | 12,2 |
| nl | 23,6 / 47,3 | 42,0 / 29,9 | 3,7 / 64,2 | 31,0 / 36,1 | 58,9 / 20,4 | 61,9 → 62,0 | 17,6 |
| pl | 36,9 / 27,4 | 50,0 / 21,4 | 4,2 / 50,1 | 30,6 / 21,8 | 67,9 / 11,2 | 70,8 → 71,2 | 7,9 |
| ro | 33,5 / 35,0 | 44,6 / 26,6 | 4,8 / 52,4 | 33,2 / 30,6 | 65,6 / 18,5 | 64,4 → 65,0 | 14,2 |
| cs | 33,9 / 32,2 | 49,4 / 20,3 | 5,9 / 52,8 | 30,4 / 27,4 | 66,2 / 13,8 | 69,0 → 69,2 | 10,1 |
| hu | 34,5 / 31,3 | 47,8 / 23,8 | 5,1 / 52,4 | 32,6 / 25,3 | 65,4 / 13,8 | 67,7 → 67,7 | 11,2 |
| sv | 19,6 / 46,9 | 40,3 / 30,9 | 2,8 / 61,2 | 24,4 / 36,2 | 54,6 / 22,4 | 58,8 → 59,6 | 17,2 |
| da | 20,6 / 47,0 | 39,4 / 31,8 | 2,8 / 60,3 | 26,5 / 39,0 | 56,7 / 22,9 | 55,4 → 55,1 | 17,9 |
| nb | 21,6 / 47,9 | 39,3 / 31,4 | 3,0 / 62,7 | 26,0 / 38,2 | 57,3 / 23,6 | 54,6 → 55,3 | 18,0 |
| fi | 34,5 / 35,5 | 41,2 / 27,9 | 4,7 / 50,8 | 25,9 / 39,6 | 58,1 / 23,5 | 59,7 → 59,8 | 12,8 |

Accent ou apostrophe oubliés avec deux touches ratées, espace ratée, cas fixes :

| Langue | `accentfaute.deux.courants` ok / wrong | `accentfaute.deux.varies` | `marche.espace.lettre` ok / missed / wrong | `marche.espace.oubli` ok / missed / wrong | `marche.cas.total.ok` |
|---|---|---|---|---|---|
| fr | 15,9 / 43,3 | 42,5 / 30,6 | 0,0 / 45,4 / 54,6 | 0,0 / 27,3 / 72,7 | 28,6 |
| en | 0,2 / 45,6 | 3,3 / 71,3 | 0,0 / 54,9 / 45,1 | 0,0 / 31,0 / 69,0 | 15,8 |
| es | 27,9 / 44,4 | 47,4 / 33,8 | 0,0 / 46,3 / 53,7 | 0,0 / 28,0 / 72,0 | 42,1 |
| de | 17,8 / 55,1 | 17,0 / 21,5 | 0,0 / 84,4 / 15,6 | 0,0 / 63,0 / 37,0 | 42,1 |
| it | 38,1 / 37,6 | 58,7 / 22,1 | 0,0 / 50,9 / 49,1 | 0,0 / 32,7 / 67,3 | 55,0 |
| pt | 24,3 / 35,4 | 52,3 / 22,7 | 0,0 / 52,3 / 47,7 | 0,0 / 30,7 / 69,3 | — |
| nl | 66,3 / 18,1 | 59,5 / 22,9 | 0,0 / 50,8 / 49,2 | 0,0 / 46,0 / 54,0 | — |
| pl | 50,1 / 18,5 | 68,6 / 14,0 | 0,0 / 63,2 / 36,8 | 0,0 / 43,3 / 56,7 | — |
| ro | 34,7 / 33,2 | 60,2 / 21,4 | 0,0 / 48,5 / 51,5 | 0,0 / 29,0 / 71,0 | — |
| cs | 41,4 / 23,0 | 57,1 / 19,1 | 0,0 / 63,6 / 36,4 | 0,0 / 46,7 / 53,3 | — |
| hu | 53,7 / 17,3 | 70,8 / 12,3 | 0,0 / 62,6 / 37,4 | 0,0 / 50,3 / 49,7 | — |
| sv | 9,5 / 31,9 | 21,8 / 36,2 | 0,0 / 52,2 / 47,8 | 0,0 / 31,7 / 68,3 | — |
| da | 2,7 / 49,9 | 6,8 / 51,6 | 0,0 / 54,6 / 45,4 | 0,0 / 34,7 / 65,3 | — |
| nb | 9,8 / 41,1 | 14,0 / 42,7 | 0,0 / 49,7 / 50,3 | 0,0 / 32,0 / 68,0 | — |
| fi | — / — | — / — | 0,0 / 78,5 / 21,5 | 0,0 / 62,7 / 37,3 | — |

Cas fixes par catégorie (réussis, en %) :

| Langue | Élision / apostrophe | Accent | Espace | Deux fautes |
|---|---|---|---|---|
| fr | 33,3 | 75,0 | 0 | 20,0 |
| en | 16,7 (apostrophe) | – | 0 | 33,3 |
| es | – | 66,7 | 0 | 66,7 |
| de | – | 71,4 (umlaut) | 0 | 50,0 |
| it | 100 | 75,0 | 0 | 66,7 |

### Ce que montrent ces chiffres

1. **Deux fautes dans un mot court : presque jamais corrigées.** Sur les mots courants de 3 ou 4 lettres, 2,8 à 5,9 % seulement sont
   retrouvés (16 à 19 % en allemand et en espagnol), et plus de la moitié sont **remplacés par un autre mot** (50 à 68 %). C'est ce
   qu'annonçait le plan : `maxDistanceForLength` ne cherche qu'une erreur sous 5 lettres, et `twoEditsMinLengthWithoutContext` bloque les
   corrections à deux erreurs sous 6 lettres sans mot précédent. À 5 lettres, 24 à 41 % ; à 6-7 lettres, 55 à 66 %, loin des 84 à 94 %
   de `longues.*.deux` (mots de 8 lettres et plus).
2. **Doigt imprécis :** avec un écart-type 1,6 fois plus grand, les mots fautifs courants bien corrigés tombent de 88 à 95 %
   (`frappe.*`) à 55 à 71 % (`marche.frappe.*`), et les mauvaises corrections passent de 2 à 8 % à 8 à 21 %. La position des appuis n'apporte presque
   rien à ce niveau (de -0,5 à +0,8 point) : elle départage des candidats que la recherche trouve déjà, elle n'en fait pas trouver.
3. **Accent ou apostrophe oubliés avec deux touches ratées :** très mal en anglais (0,2 % des mots courants : « dpnr » pour « don't »)
   et en danois (2,7 %), mal en français (15,9 %) et en allemand (17,8 %). Les langues où le banc du 19/11/2026 a activé la recherche sans
   accents (pl, cs, hu, nl, ro, it) font mieux (35 à 66 %).
4. **Espace ratée : jamais corrigée** (0 % partout, aucune logique ne coupe un mot), et le plus souvent **remplacée par un seul mot faux**
   (« offronscla » → « offrons », « ilvcrie » → « Illyrie ») : 36 à 55 % des espaces remplacées par une lettre, 50 à 73 % des espaces
   oubliées. L'allemand (16 et 37 %) et le finnois (22 et 37 %) laissent plus souvent le mot tel quel, comme un composé inconnu : c'est
   le danger, noté par le plan, de couper des composés justes.
5. **Cas fixes :** aucun cas d'espace ne passe (0 sur 32), les cas à deux fautes passent de 20 % (fr) à 67 % (es, it).

Référence régénérée pour les 15 langues (`--write-baseline`) : `AutocorrectBaselineTest` garde désormais ces chiffres, et chaque cas fixe
qui passe aujourd'hui. Le moteur n'a pas changé.

## Frappe en marchant, étape 2 : nouveau moteur de recherche, premiers chiffres (18/12/2026)

Étape 2 du plan (`docs/plan-autocorrection-frappe-en-marchant.md`) : un nouveau moteur de recherche des candidats, à côté de l'ancien,
dans le paquet `fr.junade.taipo.dictionary.search` de `:core`. **L'application garde le moteur d'origine** (`SearchEngine.LEGACY` par
défaut, `DictionaryLoader` inchangé) ; le banc mesure le nouveau avec `--engine=trie`. Les références du moteur d'origine sont
**identiques** dans les 15 langues (aucun fichier `baseline.txt` modifié, `AutocorrectBaselineTest` passe).

Ce que fait le moteur TRIE :

- **`WordTrie`** : arbre de lettres en tableaux plats (`CharArray`, `IntArray`, `LongArray`) des mots proposables et des prénoms rares,
  indexé par la forme **nue** (sans accents ni apostrophe, sauf les lettres qui ont leur propre touche : å, ä, ö, æ, ø, ñ, lues dans la
  géométrie). La forme réelle est à la feuille ; chaque nœud garde la fréquence maximale de son sous-arbre.
- **`TouchModel`** : coût de chaque pas dans l'unité de `KeyProximity.editCost` (2 = faute probable, 4 = quelconque). Avec la position de
  l'appui, le remplacement d'une lettre coûte en plus la log-vraisemblance perdue (gaussienne de `KeyProximity`), divisée par
  `CandidateScore.COST` : le score final vaut celui de l'ancien moteur (`editCost` + `touchPenalty`) pour un même alignement, sans compter
  la position deux fois.
- **`TrieSearch`** : descente de l'arbre avec une ligne de programmation dynamique par profondeur (lettre lue, remplacée, oubliée, en
  trop, inversion). Budget de coût 4,5 (3 lettres ou moins), 8,5 (4 à 8), 12,5 (9 et plus) ; au plus 2 fautes jusqu'à 8 lettres, 3
  au-delà. Accents et apostrophe : 0 faute, seulement `AccentPolicy.missingAccentCost` par différence (1 là où l'accent est léger, 2
  ailleurs). Branches coupées quand leur meilleur score possible (fréquence maximale du sous-arbre, coût minimal, bonus de contexte
  maximal) ne peut plus entrer parmi les deux premiers du concours (pas avec des habitudes actives).
- **Coupures** (`TrieSearch.splits`) : deux ou trois mots, sur une espace oubliée (coût 3 ; 8 dans les langues à composés : de, nl, sv,
  da, nb, fi, hu) ou sur une lettre voisine de la barre d'espace (coût 2, ou 3 dans ces langues ; jusqu'à moitié prix pour un appui vers
  le bas de la touche, jusqu'à 1,5 fois vers le haut). Une partie de 3 lettres ou moins est exacte (accents près), au-delà une faute
  probable est admise ; une partie d'une lettre doit être un mot courant. Élision oubliée (fr, it) : « l », « d », « qu »... suivi d'un
  mot qui commence par une voyelle ou un h, coût 0,5.
- **Score** : celui de `CandidateScore` (fréquence, habitudes, inversion, mot personnel) moins `COST` fois le coût du chemin, plus le
  bigramme ; pour une coupure, somme des ln(1 + fréquence) des mots, moins ln(total) par mot ajouté, plus bigramme (mot précédent,
  premier mot) et bigrammes entre les mots. Même `CandidateContest`, même décision qu'aujourd'hui (aucun seuil n'a changé).

Écarts au plan, voulus :

- **Parcours en profondeur avec budget** au lieu d'une file de priorité plafonnée : même ensemble de candidats dans le budget, résultat
  sans dépendance à l'ordre ni au plafond. La coupe par fréquence maximale du sous-arbre tient lieu de plafond.
- **Élision par coupure** (« l' » + mot, apostrophe ajoutée) au lieu d'entrées élidées ajoutées à l'arbre : les bigrammes livrés ne
  contiennent presque aucune forme élidée (« l'école » n'y est jamais, seuls les mots du vocabulaire y sont comptés), la liste aurait été
  vide. L'apostrophe compte pour **une faute** dans le concours, par prudence : sans cela, « l' » + un mot à une faute passerait devant
  tout mot seul à une faute.
- **Pas de coupure quand un mot seul est déjà à une faute probable** (coût 2 au plus) : une coupure compte au moins une faute, et le
  parcours des parties coûte autant que la recherche elle-même.
- **Recherche à trois erreurs de l'ancien moteur** (`CorrectionConfidence.longWordDistance`) : pas lancée avec TRIE, dont le budget admet
  déjà trois fautes au-delà de 8 lettres (le plan demande de noter ce que le nouveau moteur remplace).
- **Lettres voisines de l'espace au banc** : la géométrie du banc n'a pas la rangée du bas ; elles viennent des lettres tirées par
  `marche.espace` (`SearchSettings.spaceNeighbors`). L'application les lit dans la géométrie (`KeyProximity.isNextToSpace`).

Remplacement à deux mots dans l'application (point 6 du plan), vérifié dans le code : l'annulation (`FieldUndo.replace`) retrouve le
texte inséré par son contenu, et le rétablissement par Supprimer (`TaipoIme`, `PromptKeyHandler`) compare `corrected + boundary` au texte
avant le curseur : une espace dans la correction ne gêne ni l'un ni l'autre. La majuscule ne touche que le premier mot
(`applyOriginalCasing`, test `TrieSearchTest`). Reste à vérifier à la bascule (étape 4) : ce que les habitudes retiennent d'une
correction à deux mots (`HabitSignals.changedWord`).

### Moteur d'origine → moteur TRIE (en %, même tirages)

Frappe en marchant :

| Langue | marche.deux.courants.ok | marche.deux.courants.wrong | marche.deux.courants.3-4.ok | marche.frappe.courants.ok | marche.frappe.courants.wrong |
|---|---|---|---|---|---|
| fr | 29,9 → 28,4 | 40,4 → 40,4 | 4,7 → 5,1 | 62,7 → 59,3 | 15,1 → 16,7 |
| en | 24,9 → 23,6 | 43,9 → 40,7 | 5,1 → 4,9 | 59,6 → 57,5 | 17,0 → 16,6 |
| es | 43,0 → 42,8 | 38,8 → 45,9 | 19,3 → 26,1 | 66,3 → 64,8 | 16,0 → 19,4 |
| de | 35,2 → 37,6 | 55,6 → 62,4 | 16,2 → 24,6 | 59,5 → 64,7 | 21,1 → 24,4 |
| it | 33,6 → 31,7 | 36,0 → 34,6 | 3,1 → 3,0 | 63,5 → 61,1 | 15,2 → 15,1 |
| pt | 29,4 → 27,9 | 35,7 → 35,2 | 3,4 → 3,3 | 62,5 → 60,0 | 12,2 → 13,5 |
| nl | 23,6 → 23,4 | 47,3 → 41,9 | 3,7 → 3,6 | 62,0 → 60,2 | 17,6 → 15,3 |
| pl | 36,9 → 35,3 | 27,4 → 24,6 | 4,2 → 3,8 | 71,2 → 69,0 | 7,9 → 7,6 |
| ro | 33,5 → 31,2 | 35,0 → 35,0 | 4,8 → 4,6 | 65,0 → 62,7 | 14,2 → 14,2 |
| cs | 33,9 → 32,0 | 32,2 → 29,6 | 5,9 → 5,8 | 69,2 → 68,0 | 10,1 → 10,3 |
| hu | 34,5 → 34,0 | 31,3 → 25,4 | 5,1 → 5,3 | 67,7 → 66,0 | 11,2 → 9,0 |
| sv | 19,6 → 19,6 | 46,9 → 40,3 | 2,8 → 2,8 | 59,6 → 57,7 | 17,2 → 14,9 |
| da | 20,6 → 20,2 | 47,0 → 41,1 | 2,8 → 2,8 | 55,1 → 53,8 | 17,9 → 15,8 |
| nb | 21,6 → 21,4 | 47,9 → 42,3 | 3,0 → 3,0 | 55,3 → 54,3 | 18,0 → 15,5 |
| fi | 34,5 → 34,3 | 35,5 → 31,1 | 4,7 → 4,7 | 59,8 → 57,8 | 12,8 → 9,9 |

Accent oublié avec deux fautes, espace ratée, cas fixes :

| Langue | accentfaute.deux.courants.ok | accentfaute.deux.courants.wrong | marche.espace.lettre.ok | marche.espace.lettre.wrong | marche.espace.oubli.ok | marche.espace.oubli.wrong | marche.cas.total.ok |
|---|---|---|---|---|---|---|---|
| fr | 15,9 → 24,9 | 43,3 → 38,9 | 0,0 → 95,8 | 54,6 → 3,8 | 0,0 → 78,3 | 72,7 → 20,0 | 28,6 → 61,9 |
| en | 0,2 → 12,0 | 45,6 → 33,9 | 0,0 → 96,6 | 45,1 → 3,2 | 0,0 → 82,3 | 69,0 → 16,3 | 15,8 → 73,7 |
| es | 27,9 → 36,7 | 44,4 → 52,3 | 0,0 → 96,4 | 53,7 → 3,6 | 0,0 → 70,7 | 72,0 → 26,7 | 42,1 → 68,4 |
| de | 17,8 → 43,3 | 55,1 → 56,4 | 0,0 → 87,7 | 15,6 → 1,5 | 0,0 → 41,3 | 37,0 → 23,0 | 42,1 → 79,0 |
| it | 38,1 → 44,7 | 37,6 → 33,0 | 0,0 → 96,2 | 49,1 → 3,2 | 0,0 → 74,7 | 67,3 → 24,7 | 55,0 → 85,0 |
| pt | 24,3 → 37,8 | 35,4 → 32,3 | 0,0 → 94,6 | 47,7 → 4,1 | 0,0 → 79,0 | 69,3 → 18,3 | — |
| nl | 66,3 → 58,5 | 18,1 → 20,7 | 0,0 → 91,2 | 49,2 → 4,9 | 0,0 → 10,3 | 54,0 → 46,3 | — |
| pl | 50,1 → 42,1 | 18,5 → 23,8 | 0,0 → 91,4 | 36,8 → 5,8 | 0,0 → 72,3 | 56,7 → 22,0 | — |
| ro | 34,7 → 22,6 | 33,2 → 44,9 | 0,0 → 96,3 | 51,5 → 2,8 | 0,0 → 67,7 | 71,0 → 30,7 | — |
| cs | 41,4 → 30,1 | 23,0 → 32,7 | 0,0 → 92,2 | 36,4 → 5,4 | 0,0 → 78,0 | 53,3 → 18,3 | — |
| hu | 53,7 → 49,7 | 17,3 → 18,6 | 0,0 → 85,6 | 37,4 → 8,6 | 0,0 → 32,3 | 49,7 → 52,0 | — |
| sv | 9,5 → 13,1 | 31,9 → 28,9 | 0,0 → 95,9 | 47,8 → 3,6 | 0,0 → 26,3 | 68,3 → 60,3 | — |
| da | 2,7 → 4,1 | 49,9 → 50,0 | 0,0 → 94,3 | 45,4 → 5,0 | 0,0 → 21,3 | 65,3 → 65,3 | — |
| nb | 9,8 → 9,3 | 41,1 → 42,1 | 0,0 → 93,7 | 50,3 → 5,6 | 0,0 → 19,7 | 68,0 → 61,0 | — |
| fi | — | — | 0,0 → 87,3 | 21,5 → 5,4 | 0,0 → 42,3 | 37,3 → 37,7 | — |

Mesures d'avant (fautes simples, mots justes inconnus, phrases justes) :

| Langue | typos.courants.ok | typos.courants.wrong | typos.varies.ok | inconnus.courants.faux | inconnus.varies.faux | heldout.fautes.ok | heldout.justes.faux | phrases.justes.changees |
|---|---|---|---|---|---|---|---|---|
| fr | 94,5 → 94,3 | 3,8 → 4,2 | 93,7 → 93,7 | 74,7 → 77,3 | 65,3 → 66,7 | 94,9 → 94,4 | 0,2 → 0,2 | 0,0 → 0,0 |
| en | 93,6 → 93,6 | 2,5 → 2,5 | 93,2 → 93,2 | 63,7 → 67,3 | 61,3 → 66,7 | 95,5 → 95,5 | 0,0 → 0,0 | 0,0 → 0,0 |
| es | 94,0 → 93,6 | 3,4 → 3,8 | 93,5 → 93,5 | 73,3 → 77,7 | 70,7 → 76,0 | — | — | 0,0 → 0,0 |
| de | 96,9 → 96,8 | 3,1 → 3,2 | 97,3 → 97,3 | 97,7 → 97,7 | 78,0 → 84,7 | — | — | 0,0 → 0,7 |
| it | 95,3 → 95,3 | 2,7 → 2,9 | 95,4 → 95,4 | 82,7 → 87,3 | 76,7 → 81,7 | 97,8 → 97,6 | 0,0 → 0,0 | 0,0 → 0,0 |
| pt | 94,6 → 94,3 | 2,4 → 2,8 | 93,7 → 93,7 | 69,3 → 73,0 | 63,0 → 64,0 | 96,4 → 95,8 | 0,0 → 0,1 | 0,0 → 0,0 |
| nl | 96,0 → 96,0 | 2,4 → 2,4 | 95,9 → 95,8 | 82,7 → 83,3 | 66,3 → 65,7 | 96,7 → 96,7 | 0,0 → 0,0 | 0,0 → 0,0 |
| pl | 95,8 → 95,0 | 2,5 → 3,2 | 95,1 → 94,8 | 75,7 → 85,7 | 73,7 → 85,3 | 97,3 → 96,5 | 0,0 → 0,0 | 0,0 → 0,0 |
| ro | 92,2 → 91,3 | 5,2 → 6,3 | 92,0 → 91,2 | 81,7 → 87,0 | 80,3 → 86,3 | 96,6 → 95,5 | 0,0 → 0,0 | 0,0 → 0,0 |
| cs | 93,7 → 92,7 | 4,0 → 5,1 | 93,9 → 93,0 | 81,0 → 84,3 | 75,0 → 83,3 | 95,0 → 92,7 | 0,0 → 0,0 | 0,0 → 0,0 |
| hu | 95,7 → 94,6 | 2,6 → 3,4 | 95,1 → 93,9 | 79,0 → 80,0 | 73,7 → 72,0 | 96,0 → 94,8 | 0,0 → 0,0 | 0,0 → 0,0 |
| sv | 93,5 → 93,5 | 4,0 → 4,0 | 93,5 → 93,5 | 71,0 → 72,7 | 71,3 → 74,3 | 93,8 → 93,8 | 0,0 → 0,0 | 0,0 → 0,0 |
| da | 93,4 → 93,4 | 3,8 → 3,8 | 92,5 → 92,5 | 76,7 → 77,7 | 77,3 → 78,3 | 95,9 → 95,9 | 0,0 → 0,0 | 0,0 → 0,0 |
| nb | 92,8 → 92,8 | 3,8 → 3,8 | 92,6 → 92,6 | 75,0 → 76,7 | 77,0 → 79,0 | 94,7 → 94,7 | 0,0 → 0,0 | 0,0 → 0,0 |
| fi | 95,3 → 95,3 | 2,7 → 2,7 | 93,7 → 93,7 | 77,7 → 77,0 | 76,3 → 75,3 | 97,0 → 97,0 | 0,1 → 0,1 | 0,0 → 0,0 |

### Ce que montrent ces chiffres

1. **Espace ratée : de 0 à 85-97 %** des lettres tapées à la place de l'espace (`marche.espace.lettre.ok`), et les mauvaises corrections
   tombent de 16-55 % à 1-9 %. Espace oubliée : 0 → 67-82 % hors langues à composés (de 41 %, fi 42 %, hu 32 %, sv 26 %, da 21 %,
   nb 20 %, nl 10 % : le coût de 8 les protège, comme voulu). Cas fixes d'espace en échec : 32 → 4 (fr 6 → 2, en 7 → 0, de 6 → 1, it 6 → 0, es 7 → 1).
2. **Accent ou apostrophe oubliés avec deux touches ratées** : nettement mieux là où l'accent s'obtient par appui long (fr 15,9 → 24,9 ;
   en 0,2 → 12,0 ; de 17,8 → 43,3 ; es, it, pt + 7 à 13 points), mais **moins bien là où l'ancien moteur cherchait déjà sans accents**
   (pl, ro, cs, hu, nl : - 4 à - 12 points). Piste de réglage : un `missingAccentCost` plus faible pour ces langues.
3. **Deux fautes dans un mot court : presque rien ne change** (fr 4,7 → 5,1 % sur 3-4 lettres ; de 16 → 25, es 19 → 26). La recherche
   trouve désormais le mot, mais la décision de déclenchement, inchangée, le bloque : `twoEditsMinLengthWithoutContext` (2 fautes sous 6
   lettres sans contexte) et les marges `TWO_EDITS`. C'est le réglage de l'étape 3.
4. **Reculs à corriger à l'étape 3** : mots justes inconnus plus souvent corrigés (`inconnus.*.faux` + 1 à + 10 points, surtout pl, ro,
   cs, es, it) ; fautes simples - 0,2 à - 1,2 point dans les langues qui cherchaient sans accents ; **une phrase juste changée en
   allemand** (« entkalkt » → « enthält ») ; `marche.frappe` - 1 à - 3 points hors allemand.
5. **Temps** (banc, p50 de `correctionFor`, cette machine) : 0,35 à 1,0 ms contre 0,1 à 1,1 ms. Chronométrage à part sur 1 500 fautes
   françaises, après chauffe : p50 0,61 ms et p95 2,8 ms (moteur d'origine 0,53 et 1,7 ms). Mémoire et construction de l'arbre sur
   téléphone : étape 6.

Références du moteur TRIE enregistrées (`baseline-trie.txt`, 15 langues), pour suivre le réglage de l'étape 3. Le moteur reste derrière
`SearchEngine.TRIE`, jamais choisi par l'application tant que le banc ne montre pas qu'il fait mieux partout.


## Frappe en marchant, étape 3 : réglage du moteur TRIE (18/12/2026)

Étape 3 du plan : réglage du moteur TRIE au banc. **L'application garde le moteur d'origine** ; ses références (`baseline.txt`) sont
inchangées et `AutocorrectBaselineTest` passe. Les références du moteur TRIE (`baseline-trie.txt`, 15 langues) sont régénérées. Chaque
réglage et son effet mesuré : docs/autocorrection-roadmap.md, « Étape 3 : chaque réglage et son effet mesuré ».

Réglages retenus (moteur TRIE seulement) :

- Apostrophe tapée gardée dans le mot tapé, coût final des accents par alignement exact sur la forme réelle (l'accent d'une lettre mal
  tapée ne coûte rien de plus, retirer un accent tapé coûte une faute).
- Coupures : parties courtes courantes, élision selon les règles de `elisionRestoration`, suite attendue par les bigrammes, sauf quand
  aucun mot seul n'est trouvé et que les mots sont tapés sans faute ; parties sans faute dans les langues à composés ; coupure plus chère
  en espagnol (pas de bigrammes).
- Trois fautes là où la décision les accepte, comme le moteur d'origine (mot à trois fautes retenu seulement sans mot à deux fautes).
- Apostrophe ajoutée avec des lettres ajoutées : une faute ; accent changé avec deux fautes pas toutes deux probables : une faute.
- Décision : mot de 3 à 5 lettres à deux fautes corrigé sans contexte si les deux fautes sont probables (coût ≤ 4) et la marge ≥ 4.

### Moteur d'origine → moteur TRIE réglé (en %, mêmes tirages)

Frappe en marchant :

| Langue | marche.deux.courants.ok | marche.deux.courants.wrong | marche.deux.courants.3-4.ok | marche.frappe.courants.ok | marche.frappe.courants.wrong |
|---|---|---|---|---|---|
| fr | 29,9 → 42,5 | 40,4 → 37,3 | 4,7 → 26,6 | 62,7 → 67,1 | 15,1 → 13,7 |
| en | 24,9 → 39,7 | 43,9 → 38,0 | 5,1 → 25,4 | 59,6 → 66,0 | 17,0 → 14,2 |
| es | 43,0 → 48,0 | 38,8 → 40,2 | 19,3 → 31,0 | 66,3 → 68,8 | 16,0 → 15,1 |
| de | 35,2 → 42,3 | 55,6 → 57,5 | 16,2 → 28,6 | 59,5 → 62,9 | 21,1 → 20,9 |
| it | 33,6 → 44,6 | 36,0 → 32,2 | 3,1 → 22,6 | 63,5 → 67,3 | 15,2 → 13,8 |
| pt | 29,4 → 41,2 | 35,7 → 31,9 | 3,4 → 22,0 | 62,5 → 69,2 | 12,2 → 11,3 |
| nl | 23,6 → 35,0 | 47,3 → 42,1 | 3,7 → 19,1 | 62,0 → 65,7 | 17,6 → 15,8 |
| pl | 36,9 → 53,6 | 27,4 → 22,4 | 4,2 → 31,3 | 71,2 → 76,2 | 7,9 → 6,2 |
| ro | 33,5 → 45,5 | 35,0 → 31,2 | 4,8 → 24,7 | 65,0 → 70,7 | 14,2 → 10,9 |
| cs | 33,9 → 48,8 | 32,2 → 26,6 | 5,9 → 28,4 | 69,2 → 75,7 | 10,1 → 8,7 |
| hu | 34,5 → 49,1 | 31,3 → 24,8 | 5,1 → 26,6 | 67,7 → 73,7 | 11,2 → 8,5 |
| sv | 19,6 → 33,8 | 46,9 → 40,9 | 2,8 → 23,6 | 59,6 → 64,5 | 17,2 → 14,4 |
| da | 20,6 → 31,4 | 47,0 → 41,4 | 2,8 → 19,2 | 55,1 → 60,2 | 17,9 → 15,8 |
| nb | 21,6 → 31,2 | 47,9 → 42,5 | 3,0 → 17,7 | 55,3 → 59,8 | 18,0 → 15,8 |
| fi | 34,5 → 42,5 | 35,5 → 31,5 | 4,7 → 20,6 | 59,8 → 64,5 | 12,8 → 10,4 |

Accent oublié avec deux fautes, espace ratée, cas fixes :

| Langue | accentfaute.deux.courants.ok | accentfaute.deux.courants.wrong | marche.espace.lettre.ok | marche.espace.lettre.wrong | marche.espace.oubli.ok | marche.espace.oubli.wrong | marche.cas.total.ok |
|---|---|---|---|---|---|---|---|
| fr | 15,9 → 28,5 | 43,3 → 40,5 | 0,0 → 87,1 | 54,6 → 10,6 | 0,0 → 70,7 | 72,7 → 26,7 | 28,6 → 81,0 |
| en | 0,2 → 12,3 | 45,6 → 41,9 | 0,0 → 87,8 | 45,1 → 9,1 | 0,0 → 72,7 | 69,0 → 22,3 | 15,8 → 84,2 |
| es | 27,9 → 46,1 | 44,4 → 39,8 | 0,0 → 95,9 | 53,7 → 3,8 | 0,0 → 70,0 | 72,0 → 26,7 | 42,1 → 84,2 |
| de | 17,8 → 50,3 | 55,1 → 49,4 | 0,0 → 87,5 | 15,6 → 1,7 | 0,0 → 43,7 | 37,0 → 20,0 | 42,1 → 84,2 |
| it | 38,1 → 52,9 | 37,6 → 27,9 | 0,0 → 87,4 | 49,1 → 9,6 | 0,0 → 75,0 | 67,3 → 23,3 | 55,0 → 85,0 |
| pt | 24,3 → 47,1 | 35,4 → 24,5 | 0,0 → 85,5 | 47,7 → 10,2 | 0,0 → 71,3 | 69,3 → 25,0 | — |
| nl | 66,3 → 67,4 | 18,1 → 17,8 | 0,0 → 77,5 | 49,2 → 15,2 | 0,0 → 7,0 | 54,0 → 47,7 | — |
| pl | 50,1 → 55,1 | 18,5 → 17,2 | 0,0 → 77,4 | 36,8 → 15,1 | 0,0 → 61,0 | 56,7 → 29,0 | — |
| ro | 34,7 → 38,8 | 33,2 → 31,4 | 0,0 → 76,3 | 51,5 → 18,6 | 0,0 → 57,7 | 71,0 → 35,3 | — |
| cs | 41,4 → 46,0 | 23,0 → 23,8 | 0,0 → 75,3 | 36,4 → 16,6 | 0,0 → 61,3 | 53,3 → 30,7 | — |
| hu | 53,7 → 58,2 | 17,3 → 18,5 | 0,0 → 73,4 | 37,4 → 16,1 | 0,0 → 32,7 | 49,7 → 48,7 | — |
| sv | 9,5 → 19,8 | 31,9 → 30,1 | 0,0 → 78,0 | 47,8 → 16,3 | 0,0 → 21,0 | 68,3 → 61,0 | — |
| da | 2,7 → 6,2 | 49,9 → 48,4 | 0,0 → 77,0 | 45,4 → 17,3 | 0,0 → 18,7 | 65,3 → 62,0 | — |
| nb | 9,8 → 15,4 | 41,1 → 41,4 | 0,0 → 70,3 | 50,3 → 21,8 | 0,0 → 18,3 | 68,0 → 63,0 | — |
| fi | — | — | 0,0 → 80,2 | 21,5 → 9,4 | 0,0 → 45,3 | 37,3 → 35,0 | — |

Mesures d'avant :

| Langue | typos.courants.ok | typos.courants.wrong | longues.courants.deux.ok | inconnus.courants.faux | inconnus.varies.faux | heldout.fautes.ok | heldout.justes.faux | phrases.justes.changees |
|---|---|---|---|---|---|---|---|---|
| fr | 94,5 → 94,5 | 3,8 → 3,8 | 91,0 → 90,3 | 74,7 → 76,3 | 65,3 → 66,0 | 94,9 → 94,9 | 0,2 → 0,2 | 0,0 → 0,0 |
| en | 93,6 → 93,6 | 2,5 → 2,5 | 90,3 → 90,3 | 63,7 → 65,3 | 61,3 → 62,0 | 95,5 → 95,5 | 0,0 → 0,0 | 0,0 → 0,0 |
| es | 94,0 → 94,0 | 3,4 → 3,4 | 89,3 → 87,0 | 73,3 → 74,3 | 70,7 → 75,0 | — | — | 0,0 → 0,0 |
| de | 96,9 → 96,8 | 3,1 → 3,2 | 94,0 → 93,0 | 97,7 → 97,7 | 78,0 → 79,0 | — | — | 0,0 → 0,0 |
| it | 95,3 → 95,4 | 2,7 → 2,7 | 87,0 → 86,3 | 82,7 → 84,0 | 76,7 → 79,3 | 97,8 → 97,8 | 0,0 → 0,0 | 0,0 → 0,0 |
| pt | 94,6 → 94,6 | 2,4 → 2,4 | 91,3 → 90,3 | 69,3 → 70,3 | 63,0 → 63,3 | 96,4 → 96,4 | 0,0 → 0,0 | 0,0 → 0,0 |
| nl | 96,0 → 96,0 | 2,4 → 2,4 | 91,3 → 91,3 | 82,7 → 83,7 | 66,3 → 67,0 | 96,7 → 96,7 | 0,0 → 0,0 | 0,0 → 0,0 |
| pl | 95,8 → 95,8 | 2,5 → 2,5 | 90,0 → 90,0 | 75,7 → 74,7 | 73,7 → 71,7 | 97,3 → 97,3 | 0,0 → 0,0 | 0,0 → 0,0 |
| ro | 92,2 → 92,2 | 5,2 → 5,2 | 91,3 → 91,7 | 81,7 → 77,3 | 80,3 → 80,0 | 96,6 → 96,7 | 0,0 → 0,0 | 0,0 → 0,0 |
| cs | 93,7 → 93,8 | 4,0 → 3,9 | 93,7 → 93,7 | 81,0 → 81,3 | 75,0 → 76,3 | 95,0 → 95,0 | 0,0 → 0,0 | 0,0 → 0,0 |
| hu | 95,7 → 95,8 | 2,6 → 2,6 | 92,7 → 92,7 | 79,0 → 79,7 | 73,7 → 75,3 | 96,0 → 96,0 | 0,0 → 0,0 | 0,0 → 0,0 |
| sv | 93,5 → 93,5 | 4,0 → 4,0 | 94,3 → 94,3 | 71,0 → 72,0 | 71,3 → 73,7 | 93,8 → 93,8 | 0,0 → 0,0 | 0,0 → 0,0 |
| da | 93,4 → 93,4 | 3,8 → 3,8 | 91,3 → 91,3 | 76,7 → 77,7 | 77,3 → 78,7 | 95,9 → 95,9 | 0,0 → 0,0 | 0,0 → 0,0 |
| nb | 92,8 → 92,8 | 3,8 → 3,8 | 91,0 → 90,3 | 75,0 → 75,7 | 77,0 → 80,0 | 94,7 → 94,7 | 0,0 → 0,0 | 0,0 → 0,0 |
| fi | 95,3 → 95,3 | 2,7 → 2,7 | 84,3 → 84,3 | 77,7 → 77,7 | 76,3 → 77,3 | 97,0 → 97,0 | 0,1 → 0,1 | 0,0 → 0,0 |

### Bilan par rapport aux objectifs du plan

1. **Nette hausse de `marche.*.ok` et `accentfaute.deux.*.ok` : atteint dans les 15 langues.** Deux fautes dans un mot de 3-4 lettres :
   3-19 → 18-31 % ; `marche.deux.courants.ok` + 5 à + 17 points ; `marche.frappe.courants.ok` + 2 à + 7 ; accent + deux fautes + 1 à
   + 23 ; espace ratée 0 → 70-96 % ; cas fixes en échec fr 15 → 4, en 16 → 3.
2. **Mauvaises corrections** : en baisse presque partout. Hausses restantes : `marche.deux.courants.wrong` es + 1,4 et de + 1,9 (langues
   où la distance prime), `accentfaute.deux.courants.wrong` cs + 0,8, hu + 1,2, nb + 0,3.
3. **Phrases justes changées : 0 partout** ; `heldout.justes.faux` et `valides.*.faux` inchangés.
4. **Mots justes inconnus : objectif (+ 0,1 point au plus) non atteint** dans 13 langues : + 0,3 à + 2,6 points, es (variés) + 4,3
   (pl et ro baissent). Cas restants, surtout des **coupures en deux mots courants** d'un mot retiré du dictionnaire pour la mesure
   (« about » → « a bout », « demain » → « de main », « coastguard » → « coast guard ») : les bigrammes ne les distinguent pas des vraies
   espaces oubliées (seuil sur le nombre de suites vues : 20 % des espaces oubliées perdues pour 1 point d'inconnus). Dans la vraie liste,
   ces mots sont connus et ne sont jamais coupés.
5. **Mots longs à deux fautes** : es - 2,3, de - 1,0, pt - 1,0, fr, it, nb - 0,7 ; égaux ailleurs.
6. **Temps** (p50 du banc, 8 langues lancées en même temps sur 4 cœurs, à prendre comme un ordre de grandeur) : 0,4 à 1,4 ms contre 0,1 à
   1,1 ms ; environ deux fois le moteur d'origine. Mesure sur téléphone : étape 6.

À décider avant l'étape 4 (bascule de l'application) : accepter ces écarts sur les mots inconnus et les mots longs, ou continuer le
réglage (par exemple une mesure d'inconnus sans les mots composés de deux mots courants).

## Frappe en marchant, étape 4 : bascule (18/12/2026)

Les écarts de l'étape 3 (mots justes inconnus, mots longs, temps) sont acceptés le 18/12/2026. Le plan prévoyait qu'une langue en recul
sur `inconnus.*.faux` garde l'ancien moteur ; décision prise de basculer **les 15 langues** ensemble.

- **Application** : `DictionaryLoader` construit les dictionnaires avec `SearchSettings.forLanguage(langue, SearchEngine.TRIE)` (listes
  complètes et de démarrage). Lettres voisines de l'espace lues dans la géométrie du clavier.
- **Retour à l'ancien moteur, une version, en debug seulement** : Paramètres du clavier > Saisie intelligente > « Nouveau moteur de
  correction (debug) » (`KeyboardPreferences.isTrieSearchEnabled`). Le changer oublie les dictionnaires chargés
  (`DictionaryLoader.evictAll`), reconstruits au prochain champ. En release, toujours le nouveau moteur.
- **Banc et références** : le nouveau moteur par défaut ; `baseline.txt` contient ses chiffres (les `baseline-trie.txt` de l'étape 3)
  et `AutocorrectBaselineTest` le vérifie désormais (le test de `:core` dure donc plus longtemps). Ancienne référence :
  `baseline-engine-legacy.txt`, mesurée par `--engine=legacy`. `Dictionary` garde le moteur d'origine par défaut dans `:core` (tests
  unitaires inchangés) : c'est l'application qui choisit.
- **Corrections en deux mots et habitudes** (vérifié) : `HabitSignals.changedWord` ne retient rien d'une correction qui change le
  nombre de mots. Une coupure n'est donc ni apprise ni marquée refusée après deux annulations ; à surveiller à l'étape 5.
- **Reste du plan** : supprimer l'ancien moteur et le code devenu inutile (`indicesByLength`, masques de lettres, `touchPenalty` s'il
  ne sert plus) dans la version suivante, une fois l'étape 5 (essai sur téléphone) passée.

## Frappe en marchant, étape 6 : performances (20/12/2026)

Seuils du plan (docs/plan-autocorrection-frappe-en-marchant.md) sur un téléphone d'entrée de gamme : p95 de la correction ≤ 5 ms, p95
de la bande ≤ 8 ms, arbre ≤ 15 Mo par langue, construction ≤ 300 ms hors du thread principal.

**Constat de départ, sur PC** : le moteur TRIE de l'étape 4 dépassait déjà les seuils sur un ordinateur, alors qu'un téléphone d'entrée
de gamme est plusieurs fois plus lent (fr, p95 : mots collés 21,9 ms, deux fautes 5,6 ms, bande sur mot faux 5,4 ms). Et l'arbre se
construisait à la première correction, donc sur le thread principal, à l'espace.

**Optimisations, en Kotlin** (aucune ne change un résultat, voir « Vérification ») :

- **Construction au chargement** : `Dictionary.warmSearchIndex()` construit l'arbre dans `DictionaryLoader` (étape « arbre de
  recherche » des temps de chargement), hors du thread principal ; la première correction ne le construit plus.
- **Bande de calcul** : une ligne de la table ne calcule que les cases à `maxEdits` fautes au plus de la diagonale (les autres dépassent
  forcément le nombre de fautes permis) ; table à plat (un tableau par grandeur), pas à pas sans champ intermédiaire.
- **Coûts de remplacement** : tableau par code de lettre au lieu d'une table à clés `Char` (plus de mise en boîte à chaque ligne).
- **Branches trop courtes** : chaque nœud garde la longueur restante de son plus long mot (`WordTrie.maxRemaining`) ; le parcours
  n'entre pas dans une branche dont aucun mot n'atteint la longueur tapée moins les fautes permises.
- **Coupe par la fréquence** : `ln(1 + fréquence maximale)` calculé une fois par nœud ; un enfant que la ligne de son parent suffit à
  écarter n'est pas calculé.
- **Trois fautes en second** : sur un mot long, un premier parcours ne suit que les branches qui peuvent donner deux fautes au plus ; le
  parcours à trois fautes n'a lieu que s'il ne trouve rien (les mots à trois fautes ne servaient qu'à défaut, ordre inchangé).
- **Mots collés** : les parties qui commencent au même endroit se cherchent en un seul parcours (`TrieSearch.searchPrefixes`), au lieu
  d'un parcours par longueur ; une partie de tête n'est cherchée que si une suite peut la suivre dans le budget.
- **Bande, complétion tolérante** (`fuzzyCompletions`, les deux moteurs) : un mot n'est examiné que si ses deux premières lettres le
  permettent (avec une seule faute, l'une d'elles correspond), lues dans un tableau compact sans toucher aux chaînes.

**Vérification** : les 15 références `baseline.txt` et les références `baseline-engine-legacy.txt` fr et en, réécrites avec
`--write-baseline`, sont identiques à l'octet ; le texte des corrections et des bandes de 1 100 mots fautifs ou collés et de tous leurs
débuts (fr) est identique à celui de l'étape 5. Test unitaire : `searchPrefixes` rend les mêmes mots, coûts et fautes que des recherches
séparées, avec et sans position des appuis.

**Temps sur PC** (`--latency`, en ms, 4 cœurs ; « avant » : même outil sur le code de l'étape 5) :

| Langue | Correction, une faute p95 | Deux fautes p95 | Mots collés p95 | Bande, début de mot p95 | Bande, mot faux p95 |
|---|---|---|---|---|---|
| fr | 3,84 → 1,20 | 5,55 → 1,10 | 21,87 → 3,36 | 1,47 → 0,80 | 5,38 → 1,67 |
| en | 2,94 → 0,95 | 4,76 → 1,19 | 20,67 → 3,35 | 1,01 → 0,91 | 4,61 → 1,45 |
| de | 1,19 → 0,51 | 1,18 → 0,61 | 2,90 → 0,55 | 0,60 → 0,56 | 2,34 → 1,28 |
| es | 2,56 → 0,82 | 4,69 → 0,87 | 18,22 → 2,02 | 1,14 → 0,74 | 4,61 → 1,66 |
| pl | 3,41 → 1,07 | 4,17 → 0,91 | 16,96 → 2,33 | 0,84 → 0,44 | 5,04 → 1,51 |

Médianes (p50) en français : une faute 0,88 → 0,53, deux fautes 1,35 → 0,65, mots collés 11,9 → 2,2, bande sur mot faux 1,8 → 0,9.

**Arbre** (listes du dépôt, PC) : 3,4 à 5,3 Mo par langue (fr 5,3 ; en 4,0 ; de 5,1), bien sous les 15 Mo ; construction 40 à 80 ms par
langue, 150 ms pour le français au premier chargement (avant compilation à la volée), 65 à 95 ms ensuite.

**Pistes écartées** (mesurées) :

- Borne « longueur des mots du sous-arbre » sur le coût d'une ligne : 11 % de lignes en moins, mais une inversion de deux lettres saute
  une ligne de la table, et la borne coupait alors des chemins que l'ancien code gardait (17 mesures changées de ± 0,1 à 0,3 point en
  suédois). Retirée : le moteur ne doit pas changer de résultat à cette étape.
- Premier parcours à petit budget pour remplir le concours avant le parcours complet : - 12 % de lignes sur une faute, plus sur deux
  fautes. Pas retenu.
- Sauter la recherche des coupures quand aucune ne peut entrer parmi les deux premiers : la borne est trop lâche (le coût d'un mot seul
  pèse plus que sa fréquence), elle ne coupait presque rien.

**Reste à faire : mesurer sur téléphone**. Les seuils valent pour un téléphone d'entrée de gamme : sur PC, tout est sous 3,4 ms au p95
(mots collés, le cas le plus lourd) et sous 1,7 ms ailleurs, soit une marge d'un facteur 1,5 à 4 selon le cas. Deux moyens :

- écran **Diagnostic mémoire** (build debug, accueil > Debug) : pour chaque langue, durée de l'étape « arbre de recherche » du
  chargement, mémoire de l'arbre, puis médiane, p95, p99 et max de la correction (une faute, deux fautes, mots collés) et de la bande
  (début de mot, mot faux) ; bouton pour copier le résultat ;
- `AutocorrectionLatencyTest` (avec un ordinateur relié au téléphone) : ajoute les mots collés et la bande de suggestions à ses corpus.

Si un seuil n'est pas tenu sur le téléphone : d'abord le cache de l'arbre sur disque (construction) ou une nouvelle passe en Kotlin
(temps), puis seulement la note de décision `docs/decision-moteur-cpp.md` avant tout C++ (plan, étape 6).

### Mesure sur Pixel 9 et deuxième passe (20/12/2026)

**Pixel 9** (Android 17, écran Diagnostic mémoire, français ; build debug) :

| Mesure | Pixel 9 | Seuil |
|---|---|---|
| Correction, une faute p95 | 1,67 ms | ≤ 5 ms |
| Correction, deux fautes p95 | 2,32 ms | ≤ 5 ms |
| **Correction, mots collés p95** | **8,70 ms** | ≤ 5 ms |
| Bande, début de mot p95 | 0,74 ms | ≤ 8 ms |
| Bande, mot faux p95 | 4,75 ms | ≤ 8 ms |
| Arbre | 5,3 Mo, construit en 200 ms | ≤ 15 Mo, ≤ 300 ms |
| Première correction après le chargement | 78,9 ms | — |

Un seul seuil dépassé, les mots collés. Le Pixel 9 n'est pas un téléphone d'entrée de gamme : décision (utilisateur) de viser le Pixel 9
avec une marge plutôt que les seuils tout juste.

**D'où venait le temps des mots collés** (PC, corpus de l'écran Diagnostic) : la recherche des coupures ne comptait que pour 30 %. Les
deux tiers restants, le parcours à trois fautes d'un mot seul : aucun mot ne s'y trouve à deux fautes ou moins, et dans 77 cas sur 100
le parcours à trois fautes ne trouve rien non plus, mais il doit tout parcourir pour le savoir.

**Deuxième passe** :

- **Coupures avant les mots à trois fautes** (`Dictionary.FarSearch`, résultats identiques) : les coupures, cherchées de toute façon,
  le sont avant le parcours à trois fautes ; dès qu'un mot à trois fautes est trouvé, une branche dont aucun mot ne peut entrer parmi
  les deux premiers des mots à trois fautes et des coupures permises est coupée. Gain faible (- 8 %) : le plus souvent, ce parcours ne
  trouve rien, et rien n'est coupé tant qu'il n'a rien trouvé (un premier mot à trois fautes change les coupures permises).
- **Deux mots connus collés : pas de mot à trois fautes** (`Dictionary.isExactGlue`, change des résultats) : si une coupure lit le mot
  tapé comme deux mots de 4 lettres ou plus, tapés sans faute, l'espace oubliée ou ratée sur une lettre voisine de la barre, le mot
  seul à trois fautes n'est pas cherché. Banc, 15 langues : espace oubliée + 0,7 à + 5,3 points, espace ratée + 0,2 à + 1,6, cas fixe
  italien « ciaontutti » gagné ; en contrepartie, un ou deux mots inconnus sur 300 coupés à tort (`inconnus.*.faux` + 0,3 à + 0,7) et
  mots longs à trois fautes - 0,33 en français, anglais et finnois. Essais : sans longueur minimale, « jesuisnla » (cas fixe) et des
  mots longs à trois fautes se perdaient (- 1 à - 1,3 point) ; 5 lettres au lieu de 4 : moitié moins de gain sur l'espace oubliée.
- **Préchauffage** (`Dictionary.warmUp`, résultats identiques) : au chargement, hors du thread principal, juste après l'arbre, une
  correction et une bande sur des mots faits d'un mot courant de la liste (faute, deux fautes, mots collés, début de mot). La première
  correction ne paie plus seule les index paresseux et la compilation du code (79 ms sur Pixel 9). Nouvelle étape « préchauffage » des
  temps de chargement.
- Avec des habitudes apprises, la coupe des branches par la fréquence est désactivée (les habitudes ne sont pas bornées de la même
  façon) : mesuré sur PC, les temps ne changent presque pas (+ 0,05 à + 0,2 ms au p95), les mesures sans habitudes restent valables.

**Corpus « mots collés » de l'écran Diagnostic** : un mot sur trois a désormais une espace ratée (n ou v à sa place), comme au banc ;
avant, il n'y avait que des espaces oubliées, le cas le plus favorable à la nouvelle règle.

**Temps sur PC après la deuxième passe** (ms, p95 ; « avant » : fin de la première passe) :

| Corpus | Avant | Après |
|---|---|---|
| Écran Diagnostic, mots collés (fr, espaces oubliées et ratées) | 4,12 | 1,84 |
| Banc `--latency`, mots collés fr | 3,36 | 2,47 |
| Banc `--latency`, mots collés en | 3,35 | 3,27 |
| Banc `--latency`, mots collés es | 2,02 | 1,98 |
| Banc `--latency`, mots collés pl | 2,33 | 2,02 |

Le corpus du banc colle aussi des mots de 3 lettres (« the », « and »), que la règle laisse de côté : le gain y est plus faible, nul en
anglais. Les autres cas ne changent pas. Sur ce PC, le rapport avec le Pixel 9 était d'environ 2,2 : attendu sur Pixel 9 autour de 4 ms
pour les mots collés de l'écran Diagnostic, à confirmer. Ce qui reste : la recherche des coupures (environ 12 parcours de l'arbre par
mot collé, 0,07 ms chacun sur PC) et le premier parcours à deux fautes d'un mot long.

## Journal de frappe : corrections du 23/12/2026

Corrections tirées de trois jours de journal de frappe (détail : `docs/plan-journal-de-frappe.md`, « Premier bilan ») : a/à après un
infinitif ou un nom pluriel, accent choisi par le mot précédent, bonus du mot personnel limité à une faute, mots anglais courants
gardés dans les autres langues (`assets/dictionaries/english-words.txt`), mots rares parasites (« lez », français), apostrophe à la
place de « n » (français), espace à la place d'une lettre (« la gues » -> « langues »). Six cas a/à ajoutés à `context-cases.tsv`.
Références des 15 langues régénérées.

- Aucune phrase juste changée, aucun cas de contexte devenu faux, dans aucune langue.
- Mots justes inconnus remplacés (`inconnus.*.faux`) : nettement moins partout (français 76,67 -> 70,67 et 66,00 -> 62,33 ; danois
  78,67 -> 64,33 ; suédois 74,33 -> 64,00), surtout grâce aux mots anglais gardés.
- Reculs, tous sous 1,5 point : fautes de frappe tombant sur un mot anglais, désormais gardé (`typos.*.oubli` et `inversion` : -0,1 à
  -0,7, le plus fort en portugais, 98,4 -> 97,7) ; rattrapage par la bande (`bande.fautes.rattrapage.ok`) : jusqu'à -1,5 en danois.
- Français : `typos.courants.oubli` 79,7 -> 79,4, `typos.varies.oubli` 78,7 -> 78,5, `accentfaute.varies` 74,2 -> 74,0 ; rattrapage par
  la bande en hausse (46,86 -> 47,14).

## Journal de frappe : corrections du 29/12/2026

Corrections tirées de six jours de journal (détail : `docs/plan-journal-de-frappe.md`, « Deuxième bilan ») : à / où / là, fautes
apprises comme mots, faute sur un mot rare démentie par le mot précédent (français), inversion à côté d'un accent (toutes les langues),
lettre en trop au début, élision dont le mot porte une faute (« cedt » -> « c'est »). Onze cas ajoutés à `context-cases.tsv`.
Références des 15 langues régénérées.

- Aucune phrase juste changée, aucun cas de contexte devenu faux. Français : `contexte.la-là` 80,0 -> 87,5, `contexte.ou-où`
  85,71 -> 90,0 ; cas « jzi faim » réparé (élision).
- Inversion à côté d'un accent (`TrieSearch.isSwapAt`) : `accentfaute.courants` et `accentfaute.varies` de +1,5 à +4,5 points dans
  toutes les langues à accents (français 65,3 -> 69,2 et 74,0 -> 75,8 ; tchèque 54,8 -> 59,3 ; portugais 65,9 -> 69,7).
- Français : `heldout.fautes.ok` 94,86 -> 95,37 (fautes ratées 1,55 -> 1,03) ; rattrapage par la bande des fautes restantes 34,13 ->
  32,63 (les fautes que l'autocorrection ne corrige toujours pas sont plus difficiles). Autres reculs : tous sous 0,8 point.
