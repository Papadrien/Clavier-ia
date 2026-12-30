# Plan : nouveau moteur d'autocorrection pour la « frappe en marchant »

Dépôt : `Papadrien/Clavier-ia` (Taipo). Modèle conseillé : **Opus**.
Ce plan part du code au commit du 06/12/2026 (`Dictionary.kt`, `CorrectionConfidence.kt`, `KeyProximity.kt`, `TypedTouches.kt`,
`AutocorrectBench.kt`). La règle du projet ne change pas : chaque étape se juge au banc, et `AutocorrectBaselineTest` ne doit jamais
régresser sur `valides.*.faux`, `heldout.justes.faux` et `phrases.justes.changees`.

## Décision (18/12/2026)

On remplace le **socle de recherche** du dictionnaire (comment on parcourt les mots et comment on compte les fautes) par la méthode du
moteur d'AOSP (LatinIME), **réécrite en Kotlin** dans le module `:core`. Tout le reste reste en place et se rebranche par-dessus :
habitudes (`CorrectionHabits`, `PhraseHabits`, `NextWordModel`), dictionnaire personnel, mots appris, prénoms, règles de contexte
(`FrenchConfusions` et les autres langues), bigrammes (`NgramModel`), décision de déclenchement (`CorrectionConfidence`), bande de
suggestions, frappe glissée (`GestureDecoder`).

Si les performances sur téléphone ne suffisent pas (étape 6), on étudie le passage en C++ par le NDK, en reprenant directement le code
d'AOSP.

## Le constat

En usage réel (frappe en marchant, une main), le moteur actuel échoue sur trois cas que le banc mesure mal :

1. **Deux fautes dans un mot.** Trois verrous bloquent la correction :
   - `maxDistanceForLength` : un mot de 4 lettres ou moins n'est cherché qu'à **une** erreur ;
   - `twoEditsMinLengthWithoutContext = 6` : sous 6 lettres, une correction à deux erreurs n'est **pas appliquée** sans l'appui du mot
     précédent ;
   - les marges de `CorrectionConfidence` sont réglées sur des fautes à une erreur.
   Le banc ne teste deux ou trois erreurs que sur des mots de **8 lettres et plus**, avec des erreurs **aléatoires** (`longues.*`).
2. **Accents et apostrophe oubliés, plus des fautes de frappe** (vouloir « l'école », taper « lecple »). Un accent oublié compte
   encore comme une erreur (`accentAwareCost`, `ACCENT_SLIP_COST`). L'apostrophe n'est remise (`elisionRestoration`,
   `apostropheCorrection`) que si le reste du mot est juste. Gboard retrouve le mot, Taipo non.
3. **Lettre à la place de l'espace** (« jesuisnla », « bonjourbtoi ») ou espace oubliée. Aucune logique ne coupe un mot en deux.

La cause de fond est la structure de la recherche. `searchCandidates` passe en revue la liste des ~50 000 mots proposables. Il calcule
une distance d'édition bornée pour chacun, puis ajoute la position du doigt comme une **pénalité après coup** (`touchPenalty`). AOSP fait
l'inverse : il descend un arbre de lettres, et à chaque pas il coûte l'écart possible. Ce coût vient de la probabilité que l'appui vise
telle touche, d'après sa position. Il ajoute les accents, l'apostrophe et l'espace dans le même parcours. Plusieurs fautes passent tant
que le coût total reste bas.

## Licence : à respecter strictement

- Source autorisée : **AOSP LatinIME** (`android.googlesource.com/platform/packages/inputmethods/LatinIME`), **Apache 2.0**.
  Ajouter une entrée dans `licenses/LicenseNotice.kt` (texte Apache 2.0 et mention « contient du code adapté d'AOSP LatinIME »), et
  garder les mentions de copyright dans les fichiers repris.
- **Interdit** : copier du code de HeliBoard ou d'OpenBoard (GPL v3). La GPL imposerait de publier tout le code de Taipo sous GPL. Le
  dépôt n'a pas de licence et l'app vend un pass premium. Interdit aussi : le fork LatinIME de FUTO, dont la licence n'est pas libre
  pour un usage commercial. On peut **lire** ces projets pour comprendre, mais on ne copie aucune ligne.
- Dictionnaires : garder les listes actuelles (`dictionaries/*.txt`). N'en importer aucun d'ailleurs sans en vérifier la licence.

## Spécificités par langue (à respecter dans toutes les étapes)

Le clavier gère 15 langues (fr, en, es, de, it, pt, nl, pl, ro, cs, hu, sv, da, nb, fi). Le nouveau moteur ne doit **rien coder en dur
pour le français**. Tout ce qui varie passe par les réglages par langue qui existent déjà (`AccentPolicy`, `CorrectionConfidence`,
`KeyboardLanguage`, dispositions de `Keyboards`), complétés si besoin. Points connus :

1. **Accents : « gratuits » n'est pas vrai partout.** Le banc du 19/11/2026 (`docs/langues.md`) a déjà mesuré la recherche sans
   accents (`foldsAccentsInSearch`). Elle gagne en pl, ro, cs, hu, it et nl. Elle fait reculer fr, en, es, pt et de (une phrase juste
   allemande changée). Dans les langues nordiques, å, ä, ö, æ et ø ont leur propre touche : ce sont des lettres, pas des accents. Donc :
   - le coût d'un accent manquant est un **réglage par langue** (`AccentPolicy`), réglé au banc langue par langue ;
   - sv, da, nb, fi : å, ä, ö, æ, ø ne sont jamais repliées. Une erreur dessus se traite comme une touche voisine ;
   - roumain : garder la liste des formes sans accent qui sont de vrais mots (`ROMANIAN`, « sa », « ca », « fata »…) ;
   - fr, en, es, pt, de : partir du coût actuel et ne le baisser que si le banc le confirme sans faire monter les fausses corrections.
2. **Apostrophe et élisions : par langue.** Français : l', d', j', c', n', s', qu', m', t'. Italien : l', un', dell', all', dall',
   nell', sull', c'è. Anglais : contractions (don't, I'm, it's, can't…), déjà gérées par `apostropheCorrection`. Les autres langues
   n'ont pas d'élision : rien n'est ajouté à l'arbre pour elles. La liste vit dans un réglage par langue, pas dans le moteur.
3. **Lettre à la place de l'espace : dépend de la disposition.** Les touches voisines de la barre d'espace se lisent dans la géométrie
   de la disposition active : AZERTY, QWERTY, QWERTZ (de, cs, hu, avec y en bas), variantes nordiques, Colemak. Jamais une liste fixe.
4. **Mots composés : la coupure en deux est dangereuse.** En allemand, néerlandais, suédois, danois, norvégien, finnois et hongrois,
   les composés s'écrivent collés. Le dictionnaire ne les contient pas tous (« Haustürschlüssel »). Un composé inconnu formé de deux
   mots connus est souvent **juste** : il ne faut pas le couper. Pour ces langues :
   - la coupure **sans lettre retirée** (espace oubliée) est désactivée, sauf si le bigramme et la position de l'appui la soutiennent
     fortement ;
   - la coupure **sur une lettre voisine de l'espace** reste possible, mais avec une marge plus forte ;
   - réutiliser la reconnaissance des composés déjà présente (`isCompoundForm`, `splitsIntoKnownParts`, `CompoundRules`) : un mot
     reconnu comme composé n'est jamais coupé ;
   - ajouter au banc des composés justes à ne pas couper, pour chacune de ces langues.
5. **Langues très fléchies (fi, hu, pl, cs, ro).** Beaucoup de formes justes manquent aux listes. Le budget de fautes est plus prudent
   pour ces langues : le seuil de `inconnus.*.faux` passe avant le gain en correction.
6. **Majuscules.** En allemand, tous les noms prennent une majuscule. La règle « mot à majuscule en milieu de phrase = probable nom
   propre, pas de coupure ni de remplacement » (`protectsMidSentenceCapitals`) ne s'applique pas à l'allemand. Il faut une règle à part
   (majuscule = nom commun probable, correction autorisée vers un nom du dictionnaire).
7. **Bigrammes : l'espagnol et l'allemand n'en ont pas** (`dictionaries/bigrams/` : ni `de.txt` ni `es.txt`). Pour ces deux langues,
   la coupure en deux mots et les corrections à deux fautes sur mots courts n'ont pas de contexte pour départager. Soit les générer
   avec `tools/build_ngrams.py` (Tatoeba) **avant l'étape 3**, soit garder pour ces langues des marges plus fortes. Les générer est
   préférable, puis les déposer sur R2 comme les autres.
8. **Règles de contexte absentes** pour pl, ro, cs, hu, sv, da, nb, fi (`docs/langues.md`) : le nouveau moteur ne doit pas supposer
   qu'elles existent.

**Banc** : toutes les nouvelles mesures de l'étape 1 se lancent pour les 15 langues (`--lang=<code>`), avec la disposition d'origine de
chaque langue. Les cas fixes de `walking-cases.tsv` existent au moins en fr, en, de, es, it. Une langue qui recule sur `valides.*.faux`,
`heldout.justes.faux` ou `inconnus.*.faux` garde l'ancien réglage, même si les autres langues gagnent. Le moteur peut basculer langue par
langue à l'étape 4.

## Étape 1 : mesurer le vrai problème (banc d'abord, aucun changement de moteur)

Ajouter à `AutocorrectBench.kt` ces mesures, avec une graine fixe, en FR et EN, jeux `courants` et `varies` :

- `marche.deux.<jeu>.ok / missed / wrong` : 2 000 mots de **3 à 7 lettres**, abîmés par **deux** fautes de doigt réelles. Les fautes
  possibles sont : touche voisine (via `KeyProximity.neighborsOf`, pondérée comme le doigt gaussien de `frappe.*`), lettre oubliée,
  lettre doublée, inversion. Sous-totaux par longueur (3-4, 5, 6-7).
- `marche.frappe.<jeu>.*` : la simulation `frappe.*` existante (appuis gaussiens), avec un **écart-type environ 1,6 fois plus grand**.
  Sorties ok / missed / wrong, avec et sans position des appuis.
- `accentfaute.deux.<jeu>.*` : accent et/ou apostrophe oubliés + **deux** touches voisines ratées (FR et EN, ex. « dont » → « don't »).
- `marche.espace.<jeu>.ok / missed / wrong` : 1 000 paires de mots consécutifs tirées des phrases mises de côté
  (`tools/autocorrect-bench/heldout/`), où l'espace est remplacée par une lettre voisine de la barre d'espace (AZERTY : `c v b n`, plus
  `x` et `,` à moindre poids ; QWERTY : `c v b n m`). Ajouter 300 paires où l'espace est simplement **oubliée**. Résultat attendu : les
  deux mots séparés et corrects.

Cas fixes dans un nouveau fichier `walking-cases.tsv` (une vingtaine par langue) : « lecple » → « l'école », « jesuisnla » →
« je suis là », « cestbbon », « onvamanger », « seebyou », « jai » / « cetait » / « aujourdhui » / « tres » / « deja » abîmés.
Ajouter à `sentences-ok.txt` des **mots justes avec n, b, v ou c**, qui ne doivent jamais être coupés : « bonne », « avance »,
« combien », « canne », « vivant »…

Lancer le banc, noter les chiffres de départ dans `docs/autocorrection-bench.md`, régénérer la référence (`--write-baseline`).
Livrable : les chiffres actuels. **Rien d'autre ne change.**

## Étape 2 : nouveau socle de recherche en Kotlin, à côté de l'ancien

Nouveau paquet `fr.junade.taipo.dictionary.search` dans `:core`, en logique pure testée sur JVM. L'ancien moteur reste en place. Un
réglage interne (`SearchEngine.LEGACY` / `SearchEngine.TRIE`) choisit le moteur, et le banc doit pouvoir lancer les deux (`--engine=`)
pour comparer sur les mêmes tirages.

1. **Arbre de lettres compact** (`WordTrie`), construit au chargement à partir des mots proposables, des mots personnels et des
   prénoms. Chaque nœud porte la fréquence du mot qui s'y termine et la **fréquence maximale de son sous-arbre**, pour couper tôt les
   branches qui ne peuvent plus gagner. Stockage en tableaux plats (`IntArray` / `CharArray`), pas un objet par nœud, pour la
   mémoire et le ramasse-miettes.
   - Chaque nœud indexe la forme **nue** (sans accents ni apostrophe) et garde la forme réelle du mot à la feuille. C'est ce qui rend
     accents et apostrophe gratuits en distance.
   - Les formes élidées fréquentes (« l' », « d' », « j' », « c' », « n' », « s' », « qu' », « m' », « t' » + mot connu commençant
     par une voyelle ou un h muet) sont ajoutées comme entrées, limitées aux paires vues dans les bigrammes livrés.
2. **Modèle d'appui** (`TouchModel`). Pour chaque lettre tapée, il donne une probabilité pour chaque touche proche. Il utilise la
   position de l'appui (`TypedTouches`, déjà relevée) et la géométrie des touches (`KeyProximity`), avec une gaussienne en deux
   dimensions autour du centre de chaque touche. Sans position connue, on garde les coûts de voisinage actuels de `editCost`. Ce modèle
   **remplace** `touchPenalty` dans le nouveau moteur : ne pas compter la position deux fois.
3. **Parcours avec coût** (`TrieSearch`). On parcourt l'arbre et la frappe en même temps, avec une file de priorité (meilleur coût
   d'abord) et un plafond de candidats actifs. Coûts possibles à chaque pas :
   - la lettre tapée correspond (coût d'après `TouchModel`, presque nul si l'appui est au centre) ;
   - substitution par une touche proche (coût d'après `TouchModel`) ;
   - lettre oubliée, lettre en trop, lettre doublée, inversion de deux lettres ;
   - accent ou apostrophe manquant : coût **nul en distance**, petit coût dans le score seulement, pour départager ;
   - **espace** : sur une lettre voisine de la barre d'espace (lue dans la géométrie, pas codée en dur), ou sans lettre (espace
     oubliée), le parcours peut finir un mot et repartir de la racine pour un second. Coût d'après la position de l'appui : un appui
     vers le bas de sa touche, côté barre d'espace, rend la coupure probable. Une partie d'une lettre n'est admise que si c'est un mot
     courant de la langue (« a », « à », « y », « I »).
   - Budget : jusqu'à deux fautes pour les mots de 4 lettres, trois au-delà de 8 lettres. Le **coût total** borne la recherche, pas
     le nombre de fautes.
4. **Score final** = coût du parcours + fréquence + bigramme (mot précédent, candidat) + habitudes (`CandidateScore`, `HabitContext`,
   `PhraseHabits`), à remettre tel quel. Pour une coupure en deux mots : bigramme (mot précédent, gauche) + bigramme (gauche, droite).
5. **Branchement** : `searchCandidates` appelle `TrieSearch` quand le moteur `TRIE` est choisi, et renvoie le même `CandidateContest`.
   Les étapes avant la recherche (mot personnel, mots appris, prénoms, apostrophe, élision) et après (décision de déclenchement,
   proposition dans la bande, second candidat) restent celles d'aujourd'hui. Supprimer seulement ce que le nouveau moteur fait déjà
   lui-même, et le noter.
6. **Remplacement à deux mots** : les deux mots remplacent le mot tapé en une seule action. Une suppression juste après rétablit le
   texte tapé, et le bouton Annuler la défait (vérifier que `FieldUndo` et le rétablissement après autocorrection gèrent un
   remplacement qui contient une espace ; sinon, l'ajouter). La majuscule de début de phrase ne touche que le premier mot.

Garde-fous : jamais dans les champs sans suggestions (mot de passe, e-mail, URL, nombre) ; jamais de coupure sur un mot connu, personnel
ou appris ; un mot à majuscule en milieu de phrase n'est pas coupé (`protectsMidSentenceCapitals`). « ou », « a », « la », « sur »,
« du » restent gérés par les règles de contexte, jamais corrigés par la seule forme nue.

Tests unitaires JVM pour `WordTrie`, `TouchModel` et `TrieSearch` : cas fixes, mots qui ne doivent jamais être coupés, accents et
apostrophe remis.

## Étape 3 : réglage au banc

Comparer `--engine=legacy` et `--engine=trie` sur toutes les mesures, anciennes et nouvelles. Régler les coûts de `TouchModel`, le
budget et les marges de `CorrectionConfidence` (nouveaux types de faute : deux erreurs courtes, accent + faute, `SPACE_SLIP`).

Objectifs : nette hausse de `marche.*.ok` et `accentfaute.deux.*.ok` ; `wrong` qui ne monte pas ; `valides.*.faux`,
`heldout.justes.faux` et `inconnus.*.faux` qui ne montent pas de plus de 0,1 point ; `phrases.justes.changees` à 0. Toutes les
langues du clavier passent au banc, pas seulement FR et EN.

Noter chaque réglage et son effet mesuré dans `docs/autocorrection-roadmap.md`.

## Étape 4 : bascule

Quand `trie` bat `legacy` partout au banc : le mettre par défaut, garder `legacy` une version derrière un réglage de debug, puis le
supprimer avec le code devenu inutile (`indicesByLength`, masques de lettres, `touchPenalty` si plus utilisé).

## Étape 5 : vérifier sur téléphone

Version de test (piste interne Play Console), puis deux ou trois jours de frappe en marchant, avec les compteurs de debug de
`SuggestionController` (annulations, acceptations). Comparer à la main une vingtaine de phrases tapées sur Taipo et sur Gboard, dans les
mêmes conditions.

## Étape 6 : performances, et décision C++

Mesurer sur téléphone (`AutocorrectionLatencyTest`, macrobenchmark) : temps de `correctionFor` et de la bande (p50, p95, p99), mémoire
de l'arbre, temps de construction au démarrage du clavier.

Seuils : **p95 de la correction ≤ 5 ms** et **p95 de la bande ≤ 8 ms** sur un téléphone d'entrée de gamme ; **mémoire de l'arbre
≤ 15 Mo** par langue ; **construction ≤ 300 ms**, faite hors du thread principal.

Si les seuils sont tenus : on reste en Kotlin, fin du chantier.

Sinon, d'abord optimiser en Kotlin : arbre en tableaux, aucune allocation dans la boucle, arbre construit une fois puis mis en cache
sur disque, plafond de candidats actifs. Si ça ne suffit toujours pas, étudier le passage en C++ :
- reprendre **directement le code d'AOSP LatinIME** (Apache 2.0, voir « Licence ») pour le parcours et le modèle d'appui, compilé avec
  le NDK (CMake), appelé depuis `:core` par JNI ;
- convertir les dictionnaires au format binaire d'AOSP ;
- garder le banc : compiler aussi la bibliothèque pour l'ordinateur (Linux x86_64) afin que `AutocorrectBench` tourne toujours hors
  téléphone ;
- toutes les couches Kotlin (habitudes, contexte, décision, personnel) restent en Kotlin, au-dessus ;
- la frappe glissée reste sur `GestureDecoder` : la bibliothèque de glissé utilisée avec AOSP est fermée.
Rédiger d'abord une note de décision (`docs/decision-moteur-cpp.md`) : chiffres mesurés, effort estimé, risques. Ne pas commencer le
C++ sans cette note.

## Hors périmètre

- Complétion de plusieurs mots d'un coup à partir des tournures apprises (`NextWordModel` ne propose qu'un mot à la fois) : plan
  séparé, après celui-ci.
- Petit réseau de neurones pour le reclassement : plus tard (point 7 de la feuille de route).

## Consignes pour la session de code

- Une étape par branche et par PR. L'étape 1 seule d'abord, avec les chiffres.
- Ne jamais régénérer la référence du banc pour faire passer une régression.
- Mettre à jour `docs/autocorrection-bench.md` (nouvelles mesures), `docs/autocorrection-roadmap.md` (ce qui change, effet mesuré) et
  `docs/licences.md` (mention AOSP).
- Aucune ligne copiée de HeliBoard, OpenBoard ou FUTO.
