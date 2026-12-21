# Plan : journal de frappe (build debug seulement)

Rédigé le 21/12/2026, à valider avant de coder.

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
   classement. Tests JVM.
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

## Fichiers à retirer quand le journal ne sert plus

À compléter pendant le développement : paquet `fr.junade.taipo.journal`, activité de commentaire et sa déclaration dans le manifeste,
icône « bug », section de l'écran Debug, appels dans `SuggestionController`.
