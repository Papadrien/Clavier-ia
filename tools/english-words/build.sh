#!/bin/sh
# Mots anglais courants gardés tels quels dans les autres langues (journal de frappe du 23/12/2026 : « release », « born », « decode »
# étaient corrigés en français). Tirés de la liste anglaise du projet (dictionaries/en.txt) : 4 lettres ou plus, lettres a-z seules,
# au moins 500 occurrences. Usage : sh tools/english-words/build.sh (depuis la racine du dépôt).
awk '$2 >= 500 && length($1) >= 4 && $1 ~ /^[a-z]+$/ { print $1 " " $2 }' dictionaries/en.txt > app/src/main/assets/dictionaries/english-words.txt
