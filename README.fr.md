# Any Control

**Configuration automatique des entités :** voir [le guide Kobra X / Kobra 4](docs/auto-printer-entities.md).

<p align="center">
  <strong>Any Control pour Android et Any Slicer pour Home Assistant · Imprimantes FDM Anycubic</strong><br>
  Préparez vos modèles 3D, tranchez-les localement avec OrcaSlicer et utilisez les fonctions d'impression prises en charge via Home Assistant.
</p>

<p align="center">
  <strong>Français</strong> · <a href="README.md">English</a>
</p>

<p align="center">
  <img src="https://img.shields.io/badge/plateforme-Android-3DDC84?logo=android&logoColor=white" alt="Android">
  <img src="https://img.shields.io/badge/Home%20Assistant-OS-41BDF5?logo=homeassistant&logoColor=white" alt="Home Assistant OS">
  <img src="https://img.shields.io/badge/trancheur-OrcaSlicer-orange" alt="OrcaSlicer">
  <img src="https://img.shields.io/badge/licence-PolyForm%20Noncommercial-blue" alt="PolyForm Noncommercial">
</p>

[![Ajouter le dépôt à Home Assistant](https://my.home-assistant.io/badges/supervisor_add_addon_repository.svg)](https://my.home-assistant.io/redirect/supervisor_add_addon_repository/?repository_url=https%3A%2F%2Fgithub.com%2Fmylan52%2FAnyControl)

> **Dernières versions alpha :** [Any Control 1.7.61-alpha](https://github.com/mylan52/AnyControl/releases/tag/v1.7.61-alpha) et **Any Slicer 0.6.24-alpha**. Installer l’APK depuis les Releases ou vérifier les mises à jour dans l’application. Dépôt renommé en AnyControl, avec le même identifiant et le même historique. Conserver l’entrée actuelle de la boutique Home Assistant pour les installations existantes (ancienne URL Git redirigée) ; utiliser la nouvelle URL pour une nouvelle installation. Le tag de publication identifie le code Android ; l’add-on est distribué depuis la branche main du dépôt.
>
> **Fonctionnement actuel :** connexion Home Assistant unique pour toutes les imprimantes, tranchage local OrcaSlicer, atelier web, aperçus 3D et G-code et fonctions d’impression compatibles. La télémétrie LAN directe Anycubic reste désactivée. Le transfert dépend de l’imprimante et de l’intégration vérifiées.

## Sommaire

1. [Présentation](#présentation)
2. [Architecture](#architecture)
3. [Fonctionnalités](#fonctionnalités)
4. [Prérequis](#prérequis)
5. [Installation](#installation)
6. [Configuration et sécurité](#configuration-et-sécurité)
7. [Préparation des modèles](#préparation-des-modèles)
8. [Impression et sécurité](#impression-et-sécurité)
9. [Compilation Android et signature](#compilation-android-et-signature)
10. [Tests et limites](#tests-et-limites)
11. [Aperçu de l’interface](#aperçu-de-linterface)
12. [Organisation du dépôt](#organisation-du-dépôt)
13. [Licence](#licence)

---

## Présentation

**Any Control** associe une application Android à **Any Slicer**, un add-on Home Assistant OS. L'add-on exécute OrcaSlicer localement, avec les profils officiels Anycubic, afin de préparer et trancher les modèles depuis un Raspberry Pi ou un autre hôte Home Assistant OS compatible.

Le dépôt contient l'application Android et l'add-on situé dans `kobra_slicer/`. Son guide d'installation, ses options de configuration et la référence de son API sont détaillés dans [kobra_slicer/README.md](kobra_slicer/README.md).

## Architecture

| Composant | Rôle |
|---|---|
| Application Android | Connexion Home Assistant, profils imprimante, préparation des modèles, interface slicer, bibliothèque locale, aperçu G-code et fonctions d'impression prises en charge. |
| Any Slicer (`kobra_slicer/`) | API HTTP privée sur le port TCP `8098`, OrcaSlicer 2.5.4 et profils Anycubic, dont Kobra X avec buse de 0,4 mm. |
| Intégration Home Assistant | Fournit les appareils enregistrés, leurs entités et commandes compatibles ; les transferts nécessitent une compatibilité vérifiée. |
| Réseau privé | L'API du slicer est destinée au réseau local de confiance ou à Tailscale. Ne pas exposer directement le port `8098` sur Internet. |

## Fonctionnalités

### Application Android

- Connexion à Home Assistant et au service de tranchage configuré.
- Une URL et un jeton Home Assistant chiffrés, indépendants de l’imprimante sélectionnée. Changer de tuile change les données imprimante, pas le serveur Home Assistant.
- Jusqu’à 12 profils imprimante, détection automatique des entités, choix du modèle et de la buse, association vérifiée des appareils. Migration des anciens profils sans conserver de connexion HA par imprimante ; les associations ambiguës nécessitent une vérification.
- Appui sur la tuile pour sélectionner l’imprimante, roue dentée pour modifier, détecter ou supprimer ; personnalisation des widgets du tableau de bord.
- Préchauffage intelligent, températures buse/plateau séparées et maintenance assistée selon les entités Home Assistant vérifiées.
- Depuis 1.7.57-alpha : touche **Gérer ACE** sur la tuile de l’imprimante (ou son menu réglages). Toutes les unités associées exactement à cette imprimante dans le registre Home Assistant sont découvertes au démarrage, à l’ajout/détection d’une imprimante, à la reprise de l’application et toutes les 30 s au premier plan. La fiche de gestion relit les entités lors de l’ouverture/actualisation ; chaque ACE Pro, ACE 2 Pro et changeur intégré est séparé. Affiche température mesurée, humidité, état et temps restant de séchage, emplacement actif, matière, couleur et estimation restante de chaque bobine lorsque disponibles. Les commandes standards de l’intégration Anycubic Local Control (séchage marche/arrêt, consignes du prochain séchage, alimentation automatique au repos confirmé) sont proposées pour les entités exactes prises en charge. La température (35–65 °C, pas de 5 °C) et la durée (1–12 h, pas de 1 h) sont limitées par les attributs réels de l’entité et les plages intégrées ; le réglage de la consigne ne déclenche pas le chauffage et ne modifie pas une session active. Confirmation explicite, PIN si configuré, nouvelle lecture de l’identité/propriété et de l’état avant chaque ordre ; pas d’envoi si l’association, la commande ou les limites sont ambiguës. Pas de redirection ni de renvoi automatique d’une commande. Les unités sans entités compatibles restent en lecture seule ; un état renvoyé par Home Assistant n’est pas une preuve physique. Aucun appel de commande sur une vraie imprimante lors des tests. Validation : neuf tests JVM ciblés et compilation/lint/tests Android [CI](https://github.com/mylan52/AnyControl/actions/runs/52342188751). Cette version Android ne modifiait pas le module.
- Depuis 1.7.61-alpha : Débouchage de la buse et Retirer une pièce oubliée → Chauffer le plateau selon le filament proposent les profils Any Slicer exacts du modèle/de la buse et les matières des bobines ACE, intégrées et externes réellement confirmées, indiquées « chargée » en tête de liste. Les emplacements vides, restaurés ou non confirmés sont exclus ; une bobine chargée ne prouve pas la matière de la pièce oubliée. Pas de sélection ni de chauffe automatique : en l’absence de consigne vérifiée, saisir la valeur du fabricant de la bobine et confirmer ; les contrôles d’état au repos, d’association de la machine, de limites de chauffe et de refroidissement restent obligatoires. Buse et plateau indépendants, sans extrusion ni retrait automatique. 38 tests JVM ciblés, [tests Android (dont les deux sélecteurs), lint et compilation](https://github.com/mylan52/AnyControl/actions/runs/52413568654), certificat APK vérifiés ; pas d’essai physique ni d’installation sur téléphone. Any Slicer 0.6.24-alpha inchangé ; mettre uniquement l’APK à jour.
- Depuis 1.7.60-alpha : les compteurs d’heures cumulées des imprimantes vérifiées sont importés automatiquement dans Maintenance, sans sélectionner chaque tuile ni lancer une impression. L’application utilise Home Assistant en lecture seule. Elle accepte un capteur de durée de vie Anycubic non ambigu, ou la configuration explicite d’un administrateur via l’assistant texte `input_text.any_control_hours_sources` (longueur maximale 255) contenant une correspondance JSON entre le capteur d’état exact et le total numérique de chaque imprimante, par exemple `{"sensor.imprimante_a_status":"input_number.imprimante_a_heures_totales"}`. L’association de l’appareil, la séparation des sources et les unités explicites h/min/s sont vérifiées. Le plus grand total existant est conservé ; le temps écoulé par impression n’est pas ajouté au total synchronisé. Une valeur indisponible ou restaurée n’efface jamais un compteur. Les heures historiques absentes doivent être étalonnées séparément avant import ; aucune durée inconnue n’est inventée. 53 tests JVM ciblés, [tests Android (dont persistance isolée des deux profils), lint et compilation](https://github.com/mylan52/AnyControl/actions/runs/52405957250) et certificat APK vérifiés. Installation sur téléphone non testée. Any Slicer reste en 0.6.24-alpha.
- Depuis 1.7.59-alpha : ajouter, dupliquer ou modifier une imprimante non associée lance automatiquement la lecture des registres appareils/entités de Home Assistant en arrière-plan. Les profils en attente sont revérifiés au démarrage, à la reprise, au retour de la connexion et toutes les 30 s au premier plan ; les entités et accessoires apparus plus tard sont associés sans sélectionner chaque imprimante. Seul un appareil Anycubic éligible et unique, disposant d’une entité d’état, est associé automatiquement ; les associations existantes sont réservées, et les appareils ambigus ou précédemment associés ne sont pas réattribués sans intervention. Le bouton de détection manuelle reste dans les réglages de chaque tuile. 49 tests JVM ciblés (dont enregistrement tardif via WebSocket simulé), [tests Android, lint et compilation](https://github.com/mylan52/AnyControl/actions/runs/52392540469) et certificat APK historique vérifiés. Aucune commande physique ni installation sur téléphone. Any Slicer reste en 0.6.24-alpha, mettre uniquement l’APK à jour.
- Depuis 1.7.58-alpha : la tuile change directement d’illustration et de sous-titre pour afficher le modèle Combo lorsque son propre ACE externe est confirmé. Les photos Combo exactes sont utilisées pour les couples imprimante/ACE simple correspondants, notamment Kobra 4 + ACE 2 Pro et Kobra X + ACE 2 Pro ; pour les autres couples ou plusieurs unités, la composition affiche les illustrations exactes de la machine et des ACE détectés avec leur nombre, sans prétendre être une photo constructeur du lot. Le changeur intégré seul, une unité absente, indisponible, restaurée ou une association ambiguë ne suffit pas. Découverte au démarrage, à l’association, à la reprise puis toutes les 30 s au premier plan ; aucune modification des profils enregistrés, de la sélection, de la connexion, du tranchage ni des commandes. 31 tests JVM ciblés locaux, tests Android (dont changement d’image sur une seule tuile), lint, [compilation CI](https://github.com/mylan52/AnyControl/actions/runs/52381987141) et signature APK historique vérifiés. Pas d’essai physique ni d’installation sur téléphone ; Any Slicer reste en 0.6.24-alpha, mettre uniquement l’APK à jour.
- Catalogue de préchauffage : matériaux détectés dans les emplacements ACE/unité intégrée et bobine externe associés à l’imprimante, plus tous les profils filament exacts compatibles avec la machine/buse sélectionnée. L’add-on authentifié fournit les consignes vérifiées et le type de plateau uniquement. Les valeurs inconnues ou incohérentes ne sont pas inventées ; la saisie manuelle surveillée impose les limites du modèle, des entités réelles, l’état au repos et une confirmation explicite. Sélectionner une matière ne déclenche aucune chauffe.
- Retrait d’une pièce oubliée : chauffe facultative du plateau seul selon le PLA, PLA+, PETG, TPU ou ABS, avec confirmation explicite, surveillance et bouton d’arrêt séparé. Imprimante vérifiée au repos, froide et consignes à zéro avant chauffe. Retirer seulement après arrêt et refroidissement complet.
- Bibliothèque locale privée de modèles STL/3MF avec recherche, filtres, miniatures et historique.
- Inspection des modèles, mesures, statistiques de maillage et outils de préparation.
- Redimensionnement uniforme ou par axe, dimensions en millimètres, rotations, décalages XYZ, symétries, duplication, mise à plat et pose d'une face sur le plateau.
- Découpe planaire, peinture des supports, trous d'inserts et texte en relief/gravure, dans les limites décrites plus bas.
- Réglages slicer : qualité, filament, températures, hauteur de couche, remplissage, parois, couches supérieures/inférieures et supports.
- À partir de 1.7.56-alpha, **Par couche** est l’ordre de tranchage présélectionné, envoyé explicitement à Any Slicer compatible. Pour un 3MF original multi-emplacements, choisir les couleurs d’origine (confirmation explicite du matériau commun) ou **Imprimer en une seule couleur (monocouleur)**. Les capacités indisponibles des anciens modules sont signalées ; aucun changement silencieux du mode demandé. Vérification du résultat : ordre, couleurs, emplacements, plateau et identité du travail, y compris les récupérations et comparaisons de remplissage. Les transformations locales peuvent faire perdre couleurs ou répartition des plateaux ; l’application avertit.
- Affichage des tâches de tranchage, statistiques et fichiers G-code multi-plateaux.
- Ordre original par plateau, avertissement d’impression par objet, pastilles de couleurs et noms des profils filament source avant tranchage ; diagnostic des versions/capacités, annulation du travail serveur actif/en attente exact après confirmation et vérification de son état ; comparaison des estimations temps/grammes des mêmes plateaux entre remplissages. Une mesure inconnue reste inconnue. L’annulation ne commande jamais l’imprimante.
- Lecteur G-code passif avec navigation par couche, simulation et affichage séparé des supports.
- Export G-code et transfert conditionnel via une intégration compatible vérifiée, après confirmation explicite ; les destinations non vérifiées restent bloquées.
- Widgets de statut imprimante, thèmes clair/sombre, disposition tablette et notifications facultatives en arrière-plan.
- Détection automatique de la caméra et de l’éclairage caméra par association exacte de l’appareil Home Assistant ; les candidats ambigus nécessitent une confirmation.
- Aperçu des caméras Home Assistant, instantanés, timelapse GIF local et galerie.
- Vidéo en direct des caméras imprimante compatibles via Home Assistant (HLS ou MJPEG multipart). Ouvrir Caméra → Direct ; le HLS peut présenter un léger délai, et la lecture s’arrête en quittant le visualisateur. Les instantanés restent distingués du flux. La lecture sur téléphone reste à valider en conditions réelles.
- Analyse caméra informative facultative avec un modèle de vision Ollama hébergé localement ; l'IA ne commande jamais l'imprimante.
- Historique local des événements, échantillons de température, estimations et export JSON.
- Stock de filament, file d'attente G-code locale, préférences de notification, plage silencieuse et verrouillage PIN facultatif des commandes sensibles.
- Export et restauration chiffrés des profils de connexion et paramètres.

### Add-on Any Slicer

- Exécute OrcaSlicer 2.5.4 localement, avec 45 couples machine/buse validés dans 22 familles FDM.
- Atelier web via Ingress Home Assistant : liste des imprimantes détectées, sélection, aperçu 3D STL/3MF, réglages, historique et téléchargement.
- Depuis 0.6.24-alpha : l’onglet **Imprimantes** découvre automatiquement les ACE Pro, ACE 2 Pro et changeurs multicolores intégrés enregistrés dans Home Assistant et les associe à leur imprimante exacte. Actualisation à l’ouverture et toutes les 15 secondes sur l’onglet visible. Affichage par unité des bobines (matière, couleur, estimation restante), emplacement actif, alimentation automatique et données de séchage des ACE externes selon les entités disponibles. Les unités sans télémétrie restent non confirmées, les associations contradictoires sont ignorées et la perte de connexion efface les anciens états. Lecture seule, aucune commande ni nouveau protocole matériel. 160 tests Python, 15 tests JavaScript de transfert, essai Chromium Ingress sur registre simulé (nouvelle imprimante et deux ACE détectés automatiquement, écran mobile, perte de connexion) et [CI ARM64 + navigateur](https://github.com/mylan52/AnyControl/actions/runs/52372662533) réussis. Pas d’essai physique ; cette mise à jour du module ne nécessitait pas de nouvel APK.
- Après tranchage : aperçu 3D interactif des trajectoires du G-code par plateau et couche, incluant supports (affichage/masquage), parois, remplissage, déplacements et couleurs d’outil vérifiées. Accessible aussi depuis l’historique et les archives ; les grands aperçus peuvent être échantillonnés. Visualisation en lecture seule, sans validation physique de l’impression.
- Tranchage multi-emplacements d’un 3MF original pour Kobra X 0,4 mm uniquement : confirmation explicite du matériau commun, couleurs/affectations et tour de purge conservées. Tests OrcaSlicer réels à 7 et 19 emplacements ; aucun mélange de matériaux implicite ni transfert automatique multi-emplacements.
- Depuis 0.6.19-alpha, l’atelier demande explicitement de conserver les couleurs du 3MF ou d’imprimer en une seule couleur (monocouleur) avec le filament choisi. La conversion utilise une copie temporaire, préserve l’original et les plateaux sélectionnés ; les affectations complexes, changements de couleur personnalisés et formats non pris en charge sont refusés. Conversion monocouleur testée avec 2, 7 et 19 emplacements, notamment Kobra X et Kobra 4 0,4 mm.
- La 0.6.20-alpha prend aussi en charge les réglages reconnus des projets Bambu Studio 2.9.1.70 en monocouleur, notamment le schéma P2S à trois emplacements. Les paramètres étrangers connus sont remplacés par les profils Anycubic sélectionnés ou les valeurs par défaut du moteur OrcaSlicer épinglé. Essais réels OrcaSlicer sur Kobra X et Kobra 4 à partir d’un 3MF synthétique ; les champs ambigus, changements d’outil personnalisés et scripts de post-traitement restent refusés. Le modèle original n’est pas modifié.
- Si OrcaSlicer refuse l’impression séquentielle (par objet) en raison d’un risque de collision, sélectionner **Ordre d’impression → Par couche**, puis relancer le tranchage. Depuis 0.6.21-alpha, l’atelier web présélectionne **Par couche** lors d’un import, d’une reprise ou d’un nouveau modèle ; on peut explicitement conserver l’ordre du projet. Les anciennes requêtes API sans option conservent l’ordre du projet. Le mode par couche modifie seulement les métadonnées temporaires nécessaires, vérifie l’ordre du G-code et ne désactive jamais les contrôles de collision. La compatibilité physique reste à vérifier.
- Depuis 0.6.23-alpha : la conversion monocouleur des gros projets 3MF travaille par blocs de 64 Kio et supprime uniquement la peinture couleur. Les anciennes limites de 32 Mio par maillage et 96 Mio cumulés sont supprimées ; la limite globale du projet reste 512 Mio (source et données décompressées), sous réserve du plafond d’import configuré, du disque et des limites du moteur. Tranchage réel de 580 800 triangles peints (52 040 310 octets de XML) sur Kobra X et Kobra 4, interface web et CI ARM64 réussies. Aucun changement de l’APK 1.7.56-alpha nécessaire.
- Depuis 0.6.22-alpha : l’atelier affiche l’ordre original de chaque plateau, les pastilles et profils filament source ordonnés, les incompatibilités de version/capacités et les estimations de temps/grammes par plateau exact. L’annulation arrête uniquement le tranchage OrcaSlicer actif/en attente sélectionné ; un résultat annulé ne devient ni téléchargeable ni archivé. Essai réel Orca : annulation d’un travail actif et d’un travail en attente pendant qu’un troisième termine. Le catalogue compatible de préchauffage expose 415 associations filament–machine/buse sur 45 couples machine/buse (281 consignes buse vérifiées, 132 plateau, 101 les deux ; données manquantes/incohérentes non renseignées).
- Archivage G-code persistant facultatif dans `/share/kobra_slicer/archives` ; expiration des tâches ordinaires après 14 jours d’inactivité.
- Le changement de nom vers Any Slicer conserve le slug `kobra_x_slicer`, le port et les données des installations existantes.
- Importe les fichiers STL et 3MF et expose les profils de processus et de filament disponibles.
- Tranche les projets et renvoie l'état des tâches, les statistiques et les fichiers G-code.
- Prend en charge les projets 3MF multi-plateaux ; chaque plateau reste un fichier G-code distinct.
- Protège les routes API en validant le jeton Bearer Home Assistant auprès de l’API Core.
- Conserve les tâches et fichiers persistants dans `/share/kobra_slicer`.
- Les mises à jour sont gérées par Home Assistant Supervisor ; l’ancien updater n’est pas démarré.

## Aperçu de l’interface

Les visuels ci-dessous sont des **reconstitutions illustratives** réalisées à partir du code actuel de l’application Android. Ils présentent les principales rubriques et la navigation ; ce ne sont pas des captures d’écran en direct et les valeurs d’exemple ne correspondent pas à une session réelle de l’imprimante.

| Tableau de bord | Slicer et bibliothèque 3D |
|---|---|
| ![Tableau de bord Any Control — aperçu illustratif](docs/screenshots/dashboard.svg) | ![Slicer Any Control — aperçu illustratif](docs/screenshots/slicer.svg) |

| Caméra et surveillance | Réglages et connexion |
|---|---|
| ![Caméra Any Control — aperçu illustratif](docs/screenshots/camera.svg) | ![Réglages Any Control — aperçu illustratif](docs/screenshots/settings.svg) |

---

## Prérequis

### Application Android

- Un appareil Android compatible.
- Une instance Home Assistant accessible.
- Pour le tranchage, une instance active de l'add-on `kobra_slicer` et un jeton d’accès longue durée Home Assistant valide.
- Une connexion réseau privée de confiance. Tailscale convient à l'accès distant sans exposer publiquement le port du slicer.

### Add-on slicer

- Home Assistant OS prenant en charge les add-ons locaux.
- Hôte ARM64 recommandé ; le Raspberry Pi 5 est la plateforme de référence documentée.
- Espace disque suffisant pour les modèles importés, les fichiers temporaires et le G-code.
- Connectivité réseau entre le téléphone Android et Home Assistant.

## Installation

### Installer l'add-on depuis ce dépôt

1. Ouvrir la boutique des add-ons de Home Assistant.
2. Ouvrir le menu en haut à droite, puis **Dépôts**.
3. Ajouter l'adresse :
   `https://github.com/mylan52/AnyControl`
4. Recharger la boutique, rechercher **Any Slicer**, puis l'installer.
5. Démarrer Any Slicer et ouvrir son interface web depuis la barre latérale Home Assistant (activer l’entrée si nécessaire).
6. Dans les réglages Any Control, configurer Home Assistant une seule fois avec son URL accessible et un jeton longue durée valide. Ajouter les imprimantes par détection d’entités. Si nécessaire, renseigner séparément l’URL privée Any Slicer ; le jeton Home Assistant est réutilisé.

[Ajouter ce dépôt à Home Assistant](https://my.home-assistant.io/redirect/supervisor_add_addon_repository/?repository_url=https%3A%2F%2Fgithub.com%2Fmylan52%2FAnyControl)

### Installer comme add-on local

Pour une installation locale, copier le dossier complet `kobra_slicer/` dans le dossier `/addons/` de Home Assistant. Le chemin doit notamment contenir `/addons/kobra_slicer/config.yaml`, `Dockerfile`, `build.yaml`, `run.sh` et `server/main.py`.

Ensuite :

1. Ouvrir **Paramètres → Add-ons → Boutique des add-ons**, puis recharger la boutique.
2. Rechercher l'add-on local **Any Slicer**.
3. Configurer les options de l’add-on.
4. Installer et démarrer l'add-on.
5. Renseigner dans l’application Android l’URL du slicer et le jeton longue durée Home Assistant.

Consulter le [guide complet de l'add-on](kobra_slicer/README.md) pour les options exactes, les routes API, le fonctionnement des mises à jour et les informations relatives au certificat.

## Configuration et sécurité

- L'API du slicer écoute par défaut sur le port TCP `8098`.
- `GET /health` est le point de santé accessible sans authentification.
- Toutes les routes `/api/*` exigent `Authorization: Bearer <jeton_home_assistant>`. L’add-on valide ce jeton auprès de Home Assistant sans suivre les redirections.
- Renseigner l’option `ha_api_url` de l’add-on avec l’URL Core de confiance de votre Home Assistant (racine ou `/api/`) ; renseigner explicitement une URL Core accessible lorsque la valeur par défaut ne convient pas. Ne pas inclure d’identifiants dans cette URL.
- Utiliser un jeton d’accès longue durée Home Assistant (au moins 32 caractères), pas un mot de passe généré pour l’add-on. Ne jamais le committer ni le partager dans des captures d’écran, journaux ou tickets.
- Garder le point d'accès HTTP du slicer sur un réseau local ou Tailscale de confiance. **Ne pas créer de redirection de port Internet et ne pas exposer publiquement le port 8098.**
- Les données persistantes de l'add-on sont conservées dans `/share/kobra_slicer`.
- Le script Windows facultatif d'import du certificat n'est pas nécessaire au tranchage et n'active pas la télémétrie LAN directe.
- Les endpoints de statut et d'identification LAN Anycubic sont volontairement désactivés (HTTP 503). Le mécanisme actuel de récupération des identifiants utilise un échange HTTP non chiffré : l'add-on ne récupère donc pas le jeton LAN tournant et n'établit pas de connexion MQTT.

L'application bloque également les URL HTTP publiques pour Home Assistant et désactive les redirections HTTP automatiques pour les requêtes authentifiées HA, slicer et Ollama, afin de limiter les risques de transmission des identifiants à une autre destination.

## Préparation des modèles

L'aperçu Android vérifie le volume d'impression de l’imprimante sélectionnée, y compris les décalages des objets. Les opérations disponibles comprennent :

- Redimensionnement uniforme ou par axe et dimensions exactes en millimètres.
- Rotation, translation XYZ, symétrie et duplication.
- Pose d'une face sélectionnée sur le plateau et mise à plat.
- Découpe planaire selon X/Y/Z ou un plan personnalisé.
- Peinture des supports avec les attributs 3MF reconnus par OrcaSlicer.
- Trous verticaux pour inserts, exportés comme volumes négatifs 3MF.
- Texte en relief ou gravé sur une face supérieure plane.
- Inspection du maillage, mesures et indicateurs heuristiques de surplombs/risques.

Le modèle source est conservé tant que l'utilisateur n'exporte pas une version préparée. Certaines opérations créent des maillages simplifiés ou temporaires ; lire les limites avant d'utiliser le résultat.

## Impression et sécurité

L'add-on slicer prépare uniquement le G-code. Il ne démarre, ne met en pause, ne reprend, n'arrête, ne chauffe et ne déplace pas l'imprimante via le protocole LAN Anycubic.

Le transfert n’est proposé que pour une destination compatible vérifiée. L’envoi web est limité aux tâches mono-filament Kobra S1/S1 Max lorsque l’intégration installée fournit la fonction nécessaire ; il dépose le fichier sans sélectionner ni lancer l’impression. Le transfert Kobra X et Kobra 4 n’est pas validé par cette route : exporter le G-code et utiliser la méthode officielle compatible avec l’imprimante. Les G-code multi-emplacements sont uniquement téléchargeables. L’application Android bloque également les destinations non vérifiées et exige une confirmation explicite.

Avant de confirmer un transfert ou une impression :

1. Vérifier l'imprimante cible et le plateau.
2. Contrôler l'outil, le filament, les températures, le start/end G-code et les macros du firmware.
3. Confirmer que le G-code correspond à l'imprimante et au firmware installés.
4. Surveiller la première couche et rester à proximité de l'arrêt d'urgence.
5. Ne jamais laisser une première impression réelle sans surveillance.

Un test CI réussi ou un tranchage terminé ne valide ni la mécanique, ni le firmware, ni le comportement thermique, ni la connexion physique de l'imprimante.

## Compilation Android et signature

GitHub Actions propose des workflows de compilation Android déclenchés manuellement. Le workflow Release peut produire un APK signé ; le workflow Debug utilise une identité de signature distincte.

Pour configurer la signature de production, créer un keystore JKS dédié sur un ordinateur de confiance et ajouter ces secrets au fournisseur de compilation :

- `ANYREMOTE_KEYSTORE_BASE64` : fichier JKS encodé en Base64.
- `ANYREMOTE_STORE_PASSWORD` : mot de passe du keystore.
- `ANYREMOTE_KEY_ALIAS` : alias de la clé de signature.
- `ANYREMOTE_KEY_PASSWORD` : mot de passe de la clé.

Ne jamais committer le keystore, son contenu Base64 ou ses mots de passe. Conserver une sauvegarde hors ligne chiffrée : perdre la clé empêche les futures mises à jour signées avec la même identité.

**Migration de signature :** la clé de production est différente de l'ancienne clé Debug. Android peut refuser l'installation du premier APK Release par-dessus une version Debug. Sauvegarder les données utiles, désinstaller la version Debug, puis installer l'APK Release. Les versions Release suivantes pourront être mises à jour normalement avec la même clé.

Une signature de production fournit une identité cryptographique stable ; elle ne désactive pas Play Protect et ne garantit pas la disparition des avertissements lors d'une installation manuelle.

## Tests et limites

Le workflow ARM64 construit l'image de l'add-on et teste le démarrage de l'API, l'authentification, l'import STL, le tranchage OrcaSlicer et le téléchargement du G-code. Des contrôles supplémentaires portent sur la sécurité et l'import du certificat.

Les tests CI valident le comportement logiciel dans l'environnement de test. Ils ne remplacent pas un essai sur le véritable hôte Home Assistant et l'imprimante.

Limites connues :

- L'interface slicer Android expose les réglages courants, pas l'intégralité des paramètres OrcaSlicer.
- La peinture des supports marque des triangles entiers ; ce n'est pas un éditeur libre de structures de supports.
- Les découpes planaires ne sont pas refermées automatiquement et ne génèrent pas de connecteurs d'assemblage.
- Les trous d'inserts sont des perçages verticaux depuis la face supérieure et nécessitent un maillage de base fermé et manifold.
- Le relief et la gravure de texte sont limités aux faces supérieures planes.
- Certains projets 3MF constitués uniquement de références de composants imbriqués peuvent être partiellement représentés dans l'aperçu Android. Le 3MF original est conservé pour le tranchage lorsqu'aucune transformation n'est demandée.
- Le nettoyage du maillage supprime les triangles dégénérés et dupliqués ; il ne rebouche pas les trous et ne corrige pas les auto-intersections.
- Les analyses IA et les indicateurs visuels de risque sont informatifs et expérimentaux ; ils peuvent produire des faux positifs ou manquer un défaut.
- La télémétrie LAN Anycubic directe reste désactivée tant que son mécanisme de récupération des identifiants ne peut pas être authentifié et chiffré.

## Organisation du dépôt

- `app/` : application Android.
- `kobra_slicer/` : add-on Home Assistant OS, serveur API et moteur OrcaSlicer.
- `tools/windows/` : utilitaires Windows facultatifs, dont la préparation du certificat.
- `.github/workflows/` : workflows de compilation Android et de test ARM64 de l'add-on.

## Licence

Ce dépôt est distribué sous la licence **PolyForm Noncommercial 1.0.0**. L'utilisation, la modification et la redistribution sont autorisées pour les usages non commerciaux permis par la licence, sous réserve de respecter ses conditions et de conserver les mentions requises.

L'utilisation commerciale n'est pas accordée par cette licence. Consulter le fichier [LICENSE](LICENSE) ou le texte officiel : https://polyformproject.org/licenses/noncommercial/1.0.0.

Copyright (c) 2026 mylan52.

### Projets 3MF et historique des G-code

- L’aperçu local résout les assemblages imbriqués et les références vers les fichiers de modèle internes du 3MF. Les transformations et les unités du fichier sont prises en compte. Il s’agit d’un aperçu géométrique de l’ensemble du build, pas d’une simulation de supports, de couleur ou de volumes négatifs.
- Le bouton **Trancher le projet 3MF original** transmet le fichier sans export intermédiaire. Choisis la disposition originale (sans réorganisation forcée), ou l’arrangement automatique, puis tous les plateaux ou un numéro précis ; les plateaux Orca détectés dans les métadonnées sont proposés avec leur nom et nombre d’instances. Les réglages de tranchage Any Control restent appliqués. La conservation de disposition et la sélection ciblée nécessitent un add-on qui expose les nouvelles capacités dans `/health`.
- Après le tranchage, affiche le parcours G-code directement ou enregistre le plateau. L’historique permet de récupérer un plateau sans retrancher, depuis le cache ou le même slicer. Les tranchages interrompus côté téléphone peuvent être retrouvés via leur identifiant de tâche, sans relancer automatiquement OrcaSlicer. Les tâches peuvent expirer après 14 jours d’inactivité. Les anciennes entrées sans serveur vérifiable restent consultables mais ne sont pas téléchargées automatiquement.
