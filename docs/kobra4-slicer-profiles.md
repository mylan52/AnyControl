# Profils officiels Kobra 4 avec OrcaSlicer 2.5.4

Source constructeur : [guide Linux Anycubic Slicer Next](https://wiki.anycubic.com/en/software-and-app/anycubic-slicer-next-linux), [index du dépôt officiel](https://cdn-universe-slicer.anycubic.com/prod/dists/noble/main/binary-amd64/Packages), version 2.0.0.7, paquet du 26/11/2026. SHA-256 `fd6c63718b6dc8aee080562f5697e47570fb6b36db1bd703620a7ddae69713a2` vérifié. Le Dockerfile télécharge et extrait uniquement les ressources de configuration nécessaires ; le binaire constructeur ne s’exécute pas et le paquet n’est pas intégré au dépôt. Licence du paquet et provenance conservées dans l’image.

| Buse | Machine | Processus | Filaments | Tranchages de validation |
|---|---:|---:|---:|---:|
| 0,25 mm | 1 | 5 | 4 | 8 |
| 0,4 mm | 1 | 9 | 20 | 28 |
| 0,6 mm | 1 | 5 | 16 | 20 |
| 0,8 mm | 1 | 5 | 16 | 20 |
| Total | 4 | 24 | 56 | 76 |

Orca 2.5.4 ne possède pas ces profils à l’origine et rejette deux champs inactifs/non renseignés du constructeur : normalisation de la distance de rétraction longue de coupe (10, champ désactivé à 0), suppression de l’override `filament_flush_temp=["nil"]` pour laisser le défaut du moteur. Le profil K4 0,8 du constructeur référence par erreur les profils par défaut Kobra X ; remplacés par les profils officiels K4 0,8 existants de même qualité/matière. Le plateau PEI texturé fourni est sélectionné explicitement : le moteur CLI choisissait sinon le Cool Plate (35 °C au lieu de 60 °C dans le profil PLA officiel). [Guide des plateaux Anycubic](https://wiki.anycubic.com/en/general-knowledge/anycubic-build-plates-overview). Seuls des profils exacts, sans héritage inconnu ni écrasement d’un modèle existant, sont importés.

Validation réelle hors ligne sur OrcaSlicer 2.5.4 x86-64 : 76/76 tranchages individuels réussis, chacun contrôle les métadonnées G-code machine/nozzle/process/filament, surface PEI et température première couche issues du profil, aucune alerte. Chaque profil de qualité avec PLA de référence et chaque filament avec qualité de référence, non pas toutes les combinaisons possibles. Reproductible via `tools/validate_kobra4_profiles.py`. Aucun transfert de G-code, mouvement, chauffage ou test d’impression réel. Le slicer Android ne sélectionne que la buse stock 0,4 mm tant que les autres diamètres ne sont pas explicitement sélectionnables.
