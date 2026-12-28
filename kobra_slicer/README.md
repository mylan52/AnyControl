# Any Slicer — add-on local Home Assistant OS (Raspberry Pi 5)

[![Ajouter le dépôt à Home Assistant](https://my.home-assistant.io/badges/supervisor_add_addon_repository.svg)](https://my.home-assistant.io/redirect/supervisor_add_addon_repository/?repository_url=https%3A%2F%2Fgithub.com%2Fmylan52%2FAnyControl)
Version actuelle : **0.6.24-alpha** (découverte web automatique des ACE et changeurs multicolores).


Le service embarque OrcaSlicer 2.5.4 et les profils officiels Anycubic FDM compatibles. Depuis **0.6.11**, le modèle de machine est choisi explicitement et vérifié dans le G-code : la Kobra X et la Kobra 4 ne partagent jamais leurs profils. Le paquet constructeur Kobra 4 (Slicer Next 2.0.0.7) est automatiquement téléchargé, vérifié et extrait par le Dockerfile, sans installer son exécutable. Voir [provenance et tests des profils Kobra 4](../docs/kobra4-slicer-profiles.md). Il expose une API privée sur le port TCP 8098.

L’add-on 0.6.13-alpha expose les couples FDM machine/buse exacts installés, pour les diamètres 0,2 / 0,25 / 0,4 / 0,6 / 0,8 mm selon le modèle. Le serveur vérifie la compatibilité effective des qualités et filaments (y compris les héritages) et refuse un résultat dont le G-code ne confirme pas exactement la machine, la buse, la qualité et le filament. L’ancien serveur Kobra X reste utilisable uniquement lorsqu’il confirme explicitement le profil Kobra X 0,4 mm historique. Une mise à jour de l’APK seule ne modifie pas l’add-on sur le Raspberry Pi. Les imprimantes résine et les modèles sans preset exact validé ne sont pas tranchés par OrcaSlicer ; aucun envoi automatique de G-code n’est ajouté.

> **Important :** le bouton ouvre la boîte de dialogue officielle d'ajout de dépôt Home Assistant. Le dépôt GitHub est public et peut être ajouté à la boutique Home Assistant. Si l'add-on reste installé localement depuis `/addons/kobra_slicer`, Home Assistant ne suit toutefois pas ses commits comme une installation issue de la boutique.

## Renommage à partir de 0.6.17-alpha

Le dépôt est désormais [mylan52/AnyControl](https://github.com/mylan52/AnyControl). L’ancienne URL Git redirige vers le même dépôt. Si Any Slicer est déjà installé depuis l’ancien dépôt, conserve cette installation et son identifiant ; ne supprime pas le dépôt et ne crée pas une seconde installation. Les nouvelles installations utilisent l’URL AnyControl. / The former Git URL redirects to the same repository; keep existing installations and use the new URL for fresh installs.

L’ancien module « Kobra X Remote - Slicer » devient « Any Slicer ». Le slug `kobra_x_slicer`, le port 8098, la configuration, les chemins de stockage, les routes API et la compatibilité avec Any Control sont conservés. Une installation existante se met à jour normalement, sans désinstallation ni création d’un second module.

## Atelier web Any Slicer (depuis 0.6.14-alpha)

Dans **Paramètres → Applications (modules complémentaires) → Any Slicer**, ouvrir **Ouvrir l’interface Web** ; le panneau Any Slicer peut aussi être affiché dans la barre latérale. L’atelier utilise Ingress Home Assistant pour les administrateurs, sans jeton à recopier et sans ouverture de port Internet.

- État du moteur, version, nombre de couples imprimante/buse disponibles, tâches actives et espace disque.
- Import STL/3MF, choix exact imprimante/buse, qualité et filament, paramètres de tranchage, sauvegarde facultative ; téléchargement par plateau.
- Historique partagé avec l’APK (14 jours d’inactivité), reprise des modèles importés et accès aux G-code encore présents.
- Consultation et téléchargement des archives permanentes ; recherche des profils réellement installés. Aucun effacement automatique des archives depuis l’interface.
- L’interface ne chauffe pas, ne déplace pas et ne lance pas l’imprimante.

Le serveur conserve le port API privé 8098 et la validation Bearer existante pour l’APK. Les routes de l’atelier sont réservées au proxy Ingress Supervisor (adresse interne déterminée au démarrage à partir du nom système officiel `supervisor` ; accès refusé si la résolution est ambiguë ou impossible), à une session administrateur et à une requête provenant de l’atelier pour les POST. Elles refusent les accès directs même avec des en-têtes IP falsifiés. Le Supervisor doit transmettre les en-têtes d’identité et de groupes administrateur (version récente de HA). Aucun jeton ni secret n’est stocké dans le navigateur. Les profils et fichiers sont partagés entre les administrateurs de l’instance, comme les données du module.

Si un tranchage est interrompu en quittant l’atelier, consulter l’historique avant de le relancer. Les G-code archivés restent accessibles indépendamment de l’expiration de la tâche. Les modèles et fichiers sont traités localement ; contrôler le G-code avant impression réelle.

## Imprimantes détectées (0.6.16-alpha)

L’onglet Imprimantes affiche les machines Anycubic enregistrées par l’intégration locale Home Assistant : illustration, nom, modèle, état remonté par HA, températures et, pendant une tâche, progression et durée restante selon les entités disponibles. Le module utilise le [proxy interne documenté de Supervisor](https://contributors.home-assistant.io/apps/guides/communication/) en lecture seule ; le jeton du module ne quitte jamais le serveur. Les trois opérations autorisées sont la lecture des registres appareils/entités et des états. Aucun ordre, aucune découverte LAN, aucune requête directe à l’imprimante. L’association utilise l’identifiant d’appareil et les unique_id de l’intégration, pas les noms modifiables des entités. Les accessoires ACE restent distincts. Les états anciens ne sont pas présentés comme une connexion actuelle après échec d’actualisation. Le choix de profil reste explicite (diamètre de buse physique non détecté). Les limites d’envoi de la version précédente restent inchangées.

## Détection automatique ACE et unités multicolores (0.6.24-alpha)

Dans l’onglet **Imprimantes**, chaque tuile affiche les unités associées : ACE Pro, ACE 2 Pro, changeur multicolore intégré (distinct d’un ACE externe) ou type inconnu. Plusieurs unités et plusieurs imprimantes identiques restent séparées. La découverte s’effectue à l’ouverture de l’atelier et toutes les 15 secondes lorsque l’onglet est visible ; aucun réglage d’entité manuel nécessaire lorsque l’intégration Anycubic Local Control publie les registres et états attendus. Les identifiants Anycubic de l’unité et de son parent, les propriétaires exacts des entités et les rôles connus sont vérifiés ; les doublons/associations contradictoires sont ignorés. Une unité uniquement préenregistrée reste « présence non confirmée » ; elle ne compte pas comme connectée.

Selon les données disponibles : quatre emplacements, matériau, pastille de couleur, estimation de filament restant, emplacement actif, alimentation automatique, température, humidité, état et temps restant de séchage (ACE externes). Le changeur intégré n’affiche pas de séchage. Les entités indisponibles/restaurées ne fournissent pas de mesures actuelles ; la perte du proxy HA efface la liste. Les données représentent les rapports de HA, pas une confirmation physique. Aucun jeton, numéro de série ou identifiant d’entité ACE n’est transmis au navigateur ; aucune commande de séchage, d’alimentation ni d’impression ajoutée. Pas de modification du moteur, des profils ou des routes API de tranchage.

Validation : 160 tests Python, 15 tests JavaScript, navigateur Chromium avec proxy Ingress et registre HA simulés (arrivée automatique d’une nouvelle imprimante et de deux ACE, séparation intégré/externe, bobines, affichage mobile, perte de connexion, aucune écriture), [CI ARM64 et navigateur](https://github.com/mylan52/AnyControl/actions/runs/52372662533) réussies. Pas d’installation ni d’essai physique sur une imprimante réelle. Mise à jour du module uniquement ; Any Control 1.7.57-alpha reste compatible.

**English:** 0.6.24-alpha automatically discovers ACE Pro, ACE 2 Pro and integrated colour feeders in the Printers web tab, using exact Home Assistant device/parent identifiers and owned role entities. Multiple units and identical printer models remain separate. Refresh on opening and every 15 seconds while the tab is visible; no manual entity setup required with supported Anycubic Local Control registry data. Registry-only placeholders remain explicitly unconfirmed, conflicting ownership is ignored, unavailable/restored telemetry is omitted and failed HA access clears the list. Displays up to four slots per unit, material, colour, remaining estimate, active slot, auto feed, and external dryer temperature/humidity/activity/remaining time when reported. This is read-only HA telemetry; no dryer/feeder/print command, physical validation or slicing-engine/profile change. Local 160 Python tests, 15 JavaScript tests, and Chromium Ingress synthetic-registry testing (including new printer and two new ACE units, mobile layout and connection loss) passed, as did ARM64/browser CI linked above. Android 1.7.57-alpha is unchanged.

## Visualisateur 3D (0.6.15-alpha)

Après import STL/3MF ou récupération d’un modèle depuis l’historique, un aperçu WebGL apparaît : rotation au glissement ou aux flèches, zoom (molette, pincement ou boutons), vue du dessus, recentrage, dimensions en mm et géométries visibles. La géométrie des assemblages 3MF et leurs transformations sont conservées. Lorsqu’une correspondance exacte des plateaux du projet Orca est disponible, sélectionner un plateau à afficher et à trancher ; sinon le projet complet est affiché avec un avertissement. L’aperçu ne modifie aucun fichier et ne simule pas les supports, les volumes négatifs ou la peinture.

Pour limiter la mémoire sur Raspberry Pi, l’aperçu accepte jusqu’à 48 Mio, 150 000 triangles et des assemblages/ZIP internes bornés. Les modèles plus lourds restent disponibles au tranchage. WebGL doit être disponible sur le navigateur.

## Visualisateur des trajectoires après tranchage (0.6.18-alpha)

Après un tranchage réussi, le résultat affiche automatiquement un second aperçu, cette fois construit à partir du **vrai G-code généré par OrcaSlicer**, et non du maillage STL/3MF initial. Chaque plateau possède ses propres trajectoires ; le sélecteur permet de basculer sans relancer le tranchage. L’historique des tâches et les archives permanentes disposent aussi d’un bouton **Aperçu G-code**, avec sélection du fichier exact. Le téléchargement reste indépendant, même si l’aperçu échoue.

- Rotation 3D, zoom à la molette ou au pincement tactile, vue de dessus, recentrage et navigation clavier.
- Curseur et boutons de couche, hauteur Z, affichage de la couche seule ou cumul depuis le début de l’impression.
- Couleurs distinctes pour parois, remplissage/surfaces, extrusion non classée, **supports (verts)**, tour de purge et déplacements sans extrusion. Chaque catégorie peut être affichée ou masquée sans changer les données. Les supports sont identifiés par les commentaires de type OrcaSlicer, lorsqu’ils existent.
- Mode couleur filament si les noms et couleurs d’outil sont confirmés par les métadonnées du G-code ; supports, purge et déplacements conservent leurs couleurs distinctes. Les couleurs très sombres sont éclaircies pour le contraste.
- Les mouvements G0/G1, axes absolus/relatifs, extrusion absolue/relative, remises à zéro G92, changements Tn et rétractions sont interprétés ; les arcs G2/G3 dans le plan XY (I/J ou R) sont approchés par segments. Les transformations/modes géométriques non pris en charge sont refusés explicitement. Les macros propres au firmware et les mouvements de démarrage avant la première couche ne sont pas simulés.

Le serveur lit le G-code en flux, sans jamais le modifier ni le transmettre à l’imprimante. L’aperçu est limité à 160 Mio, 2,5 millions de lignes, 10 000 couches, 5 millions de segments interprétés et 35 secondes de traitement ; jusqu’à 220 000 segments sont affichés, avec échantillonnage explicite lorsque nécessaire. Chaque couche détectée est conservée et les premières trajectoires de chaque catégorie/couche sont préservées. Un modèle trop volumineux peut rester téléchargeable, même si sa visualisation est indisponible. Le rendu WebGL s’exécute localement dans le navigateur, sans CDN. Les filtres et le curseur n’entraînent aucune nouvelle lecture du G-code.

Routes privées réservées à l’Ingress administrateur :
- `GET /web-api/jobs/{job_id}/gcode-preview?plate=1` : aperçu d’un G-code d’un travail terminé, avec plateau vérifié.
- `GET /web-api/archives/{directory}/{filename}/preview` : aperçu du fichier archivé sélectionné.

Validation hors ligne avec OrcaSlicer 2.5.4 : surplomb STL avec supports réellement générés (147 couches, 9 856 segments, dont 2 024 segments de supports), projet 3MF à deux plateaux (15 et 30 couches), projet peint de 7 emplacements (50 couches, outils T0 et T6, couleurs confirmées). Tests Chromium ordinateur/mobile : filtre des supports modifiant réellement les trajectoires visibles, couches, zoom, rotation et pincement, sélection de plateau, historique et archives. Aucun appel vers une imprimante. **Ce visualisateur n’est pas un simulateur de firmware ni une validation de sécurité ou de conformité d’impression** ; les lignes ne représentent pas leur largeur réelle.

**English:** The 0.6.18-alpha web workspace renders the actual sliced G-code toolpaths, including supports, walls, infill, purge tower and travels. Inspect one layer or cumulative layers, switch exact plates, toggle features, view confirmed tool colours, rotate/zoom/touch-pinch. History and archives use the same private read-only viewer. Large jobs may be explicitly sampled or rejected within stated limits; no G-code is modified or sent to a printer. The preview does not simulate firmware or certify a print.

## Envoyer un G-code depuis l’atelier (0.6.15-alpha)

Dans le résultat, l’historique ou les archives, **Envoyer…** vérifie les commentaires de configuration du G-code (machine, buse, qualité et filament) et propose les destinations prises en charge. Pour les Kobra S1 et S1 Max, l’intégration communautaire [Anycubic Local Control](https://github.com/chrisfore/anycubic_ha_local) 1.6.0 et 1.7.1 expose une API compatible OctoPrint. Activez **Allow slicer uploads** pour l’imprimante concernée. L’atelier communique depuis le navigateur, exclusivement avec l’origine HTTPS de Home Assistant, en utilisant un jeton administrateur saisi dans le dialogue (jamais enregistré ni transmis au module slicer). Le registre permet de détecter les appareils exacts ou d’indiquer le numéro de série. La machine, son état disponible et la buse doivent être confirmés. Le fichier reçoit un nom unique ; **print=false et select=false** sont imposés. Aucun démarrage ni commande physique ; pas de renvoi après un résultat ambigu. Limite de 100 Mio.

Les Kobra X et Kobra 4 ne sont pas incluses dans `PRINT_MODELS` de l’intégration 1.7.1 : l’interface les signale et ne tente pas de contourner ce refus. Téléchargez le G-code sur une clé USB (suivre le manuel) ou récupérez le modèle original pour le retrancher/envoyer via Anycubic Slicer Next en mode LAN. [Guide Kobra X](https://wiki.anycubic.com/en/fdm-3d-printer/anycubic-kobra-x/lan-connection-guide) ; [guide Kobra 4](https://wiki.anycubic.com/en/fdm-3d-printer/kobra-4-combo/lan-connection-guide). Le modèle original n’est disponible que tant que la tâche existe. La compatibilité G-code physique doit être contrôlée avant impression.

## Installation sur Home Assistant OS

Le dépôt GitHub `mylan52/AnyControl` est public et peut être ajouté comme dépôt personnalisé dans la boutique Home Assistant. Un add-on déjà installé depuis `/addons/kobra_slicer` reste toutefois un add-on local ; Home Assistant ne le convertit pas automatiquement en installation suivie par le dépôt.

Installer le dossier comme add-on local :

1. Copier le dossier complet `kobra_slicer` dans le dossier `/addons/` de Home Assistant, de façon à obtenir `/addons/kobra_slicer/config.yaml`, `Dockerfile`, `build.yaml`, `run.sh` et `server/main.py`.
2. Dans Home Assistant, ouvrir **Paramètres → Add-ons → Boutique des add-ons**, puis utiliser le menu en haut à droite et **Recharger**.
3. Ouvrir la section des add-ons locaux, sélectionner **Any Slicer**, puis installer.
4. Dans l’application Android, renseigner un jeton d’accès longue durée Home Assistant valide ; le slicer le vérifie auprès de l’API Core. L’ancien jeton propre au slicer n’est plus utilisé.
5. Vérifier l’option `ha_api_url` dans les réglages de l’add-on (adresse Core de Home Assistant, par exemple `http://homeassistant:8123/api/` ou l’adresse LAN privée et le port réellement utilisés). L’ancienne adresse est conservée par défaut pour les installations existantes. Démarrer l'add-on. La première construction de l'image peut prendre un certain temps sur le Raspberry Pi 5.
6. Depuis le téléphone connecté à Tailscale, renseigner l’adresse Tailscale de **votre** Home Assistant, avec le port `8098`, dans le champ URL du slicer.

Ne pas créer de redirection de port sur la box Internet. Le port 8098 est en HTTP et doit rester accessible uniquement depuis le réseau privé/Tailscale de confiance. Le point de santé `GET /health` est sans authentification ; toutes les routes `/api/*` exigent `Authorization: Bearer <jeton_home_assistant>` et le serveur refuse tout jeton de moins de 32 caractères et ne suit pas les redirections lors de la validation.

L’option `ha_api_url` accepte une URL HTTP(S) de confiance vers votre instance Home Assistant (racine ou `/api/`). N’y saisissez ni jeton, ni identifiant, ni mot de passe ; ne redirigez jamais les jetons vers un serveur public non approuvé. Une URL mal formée déclenche une erreur 503 explicite sans requête réseau.

Les fichiers persistants sont conservés dans `/share/kobra_slicer`. Les tâches de tranchage inactives sont automatiquement supprimées après 14 jours sans accès ; consulter, trancher ou télécharger une tâche renouvelle ce délai. Cela évite l'accumulation indéfinie de modèles et de G-code sur le stockage du Raspberry Pi.

L'application Android peut enregistrer jusqu'à 12 profils de connexion chiffrés. Pour plusieurs imprimantes, chaque profil doit pointer vers le service slicer approprié et un jeton valide pour l’instance Home Assistant correspondante. Le champ `printer_host` est réservé à une future télémétrie sécurisée ; il reste facultatif et n'est pas utilisé tant que les endpoints LAN Anycubic sont désactivés. Une instance de l’add-on 0.6.11 peut préparer les fichiers de plusieurs modèles FDM associés au même Home Assistant ; chaque requête de tranchage confirme son modèle. L’envoi physique du G-code reste une fonction indépendante, soumise à ses contrôles existants.

## Certificat client Anycubic — préparation facultative

Le dépôt conserve un script PowerShell 5.1 `tools/windows/import_anycubic_certificate.ps1` pour préparer localement l'identité client d'Anycubic Slicer Next. **Cette identité n'active pas la télémétrie dans la version actuelle** : le bootstrap préalable des identifiants MQTT utilise un endpoint HTTP non chiffré, donc la connexion reste désactivée par sécurité. L'import du certificat est facultatif et ne doit pas être interprété comme une activation du statut LAN.

1. Installer et ouvrir Anycubic Slicer Next au moins une fois sur le PC Windows où il est déjà configuré.
2. Vérifier que le PC et le Raspberry Pi sont connectés à Tailscale.
3. Télécharger le script depuis le dépôt GitHub et l'exécuter dans Windows PowerShell (pas besoin de copier/coller le certificat ou la clé dans une conversation).
4. Saisir l'adresse IPv4 Tailscale du module (100.64.0.0/10), puis le jeton longue durée Home Assistant utilisé dans Any Remote. Depuis le SSO (version 0.6.2), l'API du slicer valide directement ce jeton auprès de Home Assistant : l'ancien jeton API propre au slicer ne fonctionne plus. Le script refuse les noms DNS, les adresses publiques et les IP LAN ordinaires avant de demander le jeton. Le jeton est demandé en saisie sécurisée.
5. Le script extrait localement les blocs PEM de `cloud_mqtt.dll`, les transmet uniquement à l'API authentifiée sur le réseau privé et le serveur vérifie la paire certificat/clé avant de l'installer avec des permissions restrictives.

Le script ne déclenche aucune action sur l'imprimante. Ne jamais publier ni partager le fichier de clé privée. Il n'est pas nécessaire de lancer ce script pour utiliser le tranchage et le téléchargement du G-code. Même après import, les endpoints de statut restent désactivés tant qu'un bootstrap chiffré et authentifié n'a pas été démontré.

## API

- `GET /health` : disponibilité du moteur, état des profils, version de l'add-on et état de l'auto-updater (sans authentification). Aucun identifiant GitHub ni SHA privé n'est exposé.
- `GET /api/machines` : couples machine/buse exacts installés et compatibles (Bearer requis), avec diamètre canonique, nombres de qualités/filaments, `layer_height_min`, `layer_height_max` (mm) et `bed_temperature_max` (°C, plafond de saisie de l’application).
- `GET /api/profiles?machine=Anycubic%20Kobra%204%200.4%20nozzle` : profils exacts, machine confirmée, qualité et filament par défaut (Bearer requis). Sans paramètre, compatibilité Kobra X historique uniquement.
- `GET /api/printer/status` : volontairement désactivé (HTTP 503). Le bootstrap des identifiants MQTT utilise actuellement HTTP non chiffré ; la présence d'un certificat MQTT ne protège pas cet échange initial. Aucun identifiant n'est demandé à l'imprimante.
- `GET /api/printer/identify` : volontairement désactivé (HTTP 503). L'endpoint Anycubic `/info` transmet un jeton LAN tournant en HTTP non chiffré ; aucune requête n'est donc envoyée tant qu'un mécanisme de bootstrap authentifié/chiffré n'a pas été vérifié.
- `POST /api/models` : import multipart STL/3MF non vide (Bearer requis). Les fichiers vides reçoivent HTTP 422.
- `POST /api/jobs/{id}/slice` : tranchage (Bearer requis), fournir le champ JSON `machine` avec le nom exact reçu de `/api/profiles`. Le serveur refuse les profils incompatibles et vérifie les métadonnées des G-code obtenus. `plate=0` demande à OrcaSlicer de trancher tous les plateaux du projet 3MF ; une valeur positive cible un plateau précis.
- `GET /api/jobs/{id}` : état, statistiques et liste des G-code par plateau (Bearer requis).
- `GET /api/jobs/{id}/gcode?plate={n}` : téléchargement du G-code du plateau `n` (Bearer requis). Sans paramètre, conserve la compatibilité et renvoie le premier G-code.

## Couverture exacte des modèles et buses (0.6.13-alpha)

Source : profils OrcaSlicer **2.5.4** épinglés, plus le paquet constructeur Anycubic Slicer Next **2.0.0.7** épinglé par SHA-256. Les importateurs extraient uniquement les presets Kobra 4 et les six diamètres supplémentaires Kobra X / S1 absents d'Orca 2.5.4. Ils n'exécutent pas l'application constructeur et n'écrasent aucun preset existant ; les déclarations de compatibilité issues des héritages sont conservées.

| Famille | Diamètres (mm) |
|---|---|
| Kobra X, Kobra 4, Kobra S1, Kobra S1 Max, Kobra 3 Max V2 | 0,25 / 0,4 / 0,6 / 0,8 |
| Kobra 3, Kobra 3 V2 | 0,2 / 0,4 / 0,6 / 0,8 |
| Kobra 3 Max | 0,4 / 0,6 / 0,8 |
| Kobra, Kobra Neo, Plus, Max, séries Kobra 2 (2, Neo, Pro, Plus, Max) | 0,4 |
| Vyper, 4Max Pro, 4Max Pro 2, Chiron, i3 Mega S | 0,4 |

Le serveur expose **45 couples machine/buse, 22 familles**, 191 associations qualité et 415 associations filament dans les bundles vérifiés. Les nombres comptent une association lorsqu'un même preset explicitement compatible existe pour plusieurs machines. Les profils constructeur qui chevauchent un couple déjà fourni par Orca restent hors import : aucun remplacement silencieux d'un bundle validé. Le Kobra Go n'a pas de preset exact dans ces bundles (le [constructeur indique Cura](https://wiki.anycubic.com/en/fdm-3d-printer/kobra-go)), et Predator n'a pas de filament explicitement compatible dans Orca 2.5.4. Les deux restent indisponibles pour ce moteur ; aucune conversion approximative. Les Photon nécessitent un moteur résine.

### Modèles anciens sans profil exact intégré : références constructeur

| Modèle | Source officielle vérifiée | Limite |
|---|---|---|
| Kobra Go | [Wiki Anycubic, profils Cura](https://wiki.anycubic.com/en/fdm-3d-printer/kobra-go) | Paramètres Cura disponibles ; pas de preset Orca exact dans les sources épinglées. |
| i3 Mega, Mega X | [Support de la série Mega](https://store.anycubic.com/blogs/videos/all-you-need-to-know-about-anycubic-i3-mega), [Mega X](https://store.anycubic.com/blogs/news/all-you-need-to-know-about-mega-x) | Manuels et Cura 15.04.6 ; aucun preset Orca exact confirmé pour ces deux modèles. Le profil i3 Mega S intégré n’est pas substitué. |
| Mega Pro | [Page constructeur Mega Pro](https://store.anycubic.com/products/mega-pro) | Manuel et Cura 15.04.6 ; aucun preset Orca exact confirmé. |
| Predator | [Support Predator](https://store.anycubic.com/blogs/videos/all-you-need-to-know-about-anycubic-predator) | Manuel et Cura 15.04.6 ; preset Orca machine seul, pas de filament explicitement compatible. |
| Kossel / Kossel Plus | [Support Kossel](https://store.anycubic.com/blogs/videos/all-you-need-to-know-about-anycubic-kossel), [Kossel Plus](https://store.anycubic.com/products/anycubic-kossel-3d-printer) | Manuels, firmware et Cura 15.04.6 ; aucun preset Orca exact confirmé. |
| 4Max original | [Guide constructeur d'import des profils Cura](https://store.anycubic.com/blogs/3d-printing-guides/how-to-import-anycubic-fdm-3d-printer-profiles-to-cura) | Aucun preset exact confirmé pour le 4Max original ; les références [4Max Pro](https://store.anycubic.com/products/anycubic-4max-pro-3d-printer) et [4Max Pro 2.0](https://store.anycubic.com/products/4max-pro-2-0) sont distinctes et déjà intégrées. |

Ces références permettent de consulter les ressources du fabricant, pas d’activer des profils inconnus dans le service actuel. Cura et Orca ne partagent pas le même format de profils. Aucun transfert, conversion ou G-code d’une autre machine n’est autorisé par cette liste.

Le JSON de `POST /api/jobs/{id}/slice` accepte `machine` (nom exact retourné par `GET /api/profiles?machine=...`) et éventuellement `nozzle` (chaîne exacte ; doit correspondre au nom machine). Tout désaccord est rejeté. Une couche manuelle doit rester dans les limites déclarées par la machine, plafonnées à 80 % du diamètre ; laisser `layer_height` à `null` conserve le profil qualité officiel. La limite de saisie plateau Kobra X/Kobra 4 est 100 °C pour toutes les buses ; ailleurs 120 °C est le plafond général de saisie existant, non une promesse matérielle de température admissible.

Le diamètre logiciel doit correspondre à la **buse réellement installée**. La disponibilité d'un profil matière ne garantit pas la compatibilité physique (matériaux abrasifs, température, plateau, état de la machine). Tests locaux : **561/561 tranchages** réels avec OrcaSlicer 2.5.4 (une qualité à la fois avec le filament par défaut, puis chaque autre filament avec la qualité par défaut), plus **8/8 scénarios HTTP 3MF** sur Kobra X 0,6 et Kobra 4 0,25 mm (supports, découpe, deux plateaux, plateau 2 seul), et leurs téléchargements associés. Il ne s’agit pas de toutes les permutations qualité × filament ni d’une validation physique. Aucune imprimante n’a reçu de commande.

## Archivage facultatif des G-code sur Home Assistant

La nouvelle option `archive_gcode` du POST de tranchage accepte uniquement un booléen ; omise ou `false`, elle ne crée aucun fichier d’archives. L’application peut déterminer la prise en charge grâce à `gcode_archive: true` dans `GET /api/profiles` et dans les capacités de `GET /health`.

Avec `archive_gcode: true`, seuls les G-code validés du tranchage réussi sont copiés sous `/share/kobra_slicer/archives/`, dans un dossier unique daté, comprenant le nom du modèle, l’identifiant du travail et un identifiant unique du tranchage. Les noms de fichier incluent le nom du modèle et le numéro de plateau. Un tranchage de tous les plateaux archive tous les G-code ; un tranchage sélectif archive uniquement le plateau demandé. Chaque nouvelle exécution conserve les archives précédentes. Aucun envoi vers l’imprimante et aucune nouvelle permission réseau.

La réponse JSON inclut `archive: {status, path, plates, error}`. Le statut est `disabled`, `saved` ou `error` ; si sauvegardé, `path` est relatif à `/share/kobra_slicer`, et `plates` contient `plate`, `filename`, `size` pour chaque fichier ; sinon `path` est nul et la liste vide. Le statut est également conservé dans les métadonnées du travail. Une erreur de sauvegarde (quota, disque ou accès) ne transforme pas un tranchage valide en échec : le G-code temporaire reste téléchargeable, mais l’interface doit afficher clairement que l’archivage a échoué.

Le répertoire persiste indépendamment du cache de travaux supprimé après 14 jours. Quota total de 5 Gio pour les archives ; au moins 128 Mio libres doivent rester sur le volume. Les archives ne sont pas effacées automatiquement : l’utilisateur peut supprimer les anciennes archives via son accès au dossier partagé Home Assistant. La publication d’un lot est atomique et ne remplace jamais un dossier existant ; les liens symboliques sont refusés. Une interruption brutale du processus avant publication peut laisser un dossier caché `.staging-…` non publié, compté dans le quota ; le retirer manuellement uniquement lorsque le service est arrêté. Les fichiers d’archives sont accessibles aux utilisateurs ayant accès au dossier partagé : ne pas exposer ce dossier publiquement.

## Projets 3MF multi-emplacements (0.6.17-alpha)

L’atelier détecte les emplacements filament à partir de `Metadata/project_settings.config` et vérifie leur cohérence avec les couleurs et les indices déclarés. Après import ou reprise d’un projet, il affiche le nombre d’emplacements et leurs couleurs. Pour un projet multi-emplacements, choisir le matériau puis confirmer explicitement **Appliquer le profil filament choisi à tous les emplacements du projet en conservant leurs couleurs et leur peinture**. Cette option remplace les profils matériau propres à chaque emplacement par le profil exact choisi, sans réécrire le 3MF, sans supprimer les couleurs ni modifier les indices de peinture. Elle ne permet pas de choisir différents matériaux indépendants par emplacement.

La prise en charge multi-emplacements est validée numériquement pour la **Kobra X avec buse 0,4 mm**, jusqu’à 19 emplacements déclarés ; le modèle de test réel OrcaSlicer comportait 7 emplacements, 7 couleurs distinctes, de la peinture et des changements d’outil. Les essais multi-emplacements avec les buses Kobra X 0,25/0,6/0,8 mm ont échoué dans OrcaSlicer (paramètres de changement de filament ou restriction température) et ces combinaisons sont bloquées ; les profils mono-emplacement restent disponibles. Cela ne garantit pas la capacité des bobines/ACE installées ni leur ordre réel. Vérifier les bobines, couleurs et accessoires physiques avant toute impression ; les G-code multi-emplacements sont **téléchargeables localement uniquement**, sans transfert depuis l’atelier. L’ancien transfert web mono-filament refuse tout G-code contenant plusieurs identifiants filament, y compris si ceux-ci sont identiques.

- `GET /api/jobs/{job_id}/filament-slots` (Bearer requis) ou équivalent Ingress privé `GET /web-api/jobs/{job_id}/filament-slots` : `{"count":7,"colors":["#FF0000", ...]}`. Pour un STL ou 3MF mono-emplacement, `count=1`, `colors=[]`.
- `GET /health` → `capabilities.confirm_same_filament_all_slots=true` ; `GET /api/profiles` → `confirm_same_filament_all_slots=true`.
- `POST /api/jobs/{job_id}/slice` : `confirm_same_filament_all_slots: true`, uniquement après confirmation explicite ; absent ou faux, une demande multi-emplacements est refusée en HTTP 400. Les anciennes demandes mono-emplacement restent compatibles. Les métadonnées manquantes, incohérentes, dangereuses ou trop volumineuses sont refusées sans conversion.
- Les sept profils sont chargés explicitement dans OrcaSlicer et chacun des identifiants du G-code est contrôlé, avec les couleurs et leur ordre exacts. La liste est retournée dans `filament_presets`, `filament_colors` et `filament_slot_count`. Aucun remplacement implicite par Generic PLA.
- En cas d’échec du moteur, l’historique conserve le nom du modèle, la machine, la buse, les profils demandés, le code et l’explication de l’erreur (sans chemins internes), sans présenter un ancien G-code comme valable.

Validation hors ligne : un projet synthétique peint 3MF à 7 emplacements et 7 couleurs a tranché avec OrcaSlicer 2.5.4 via l’API de l’atelier après accord explicite. Les 7 identifiants du profil exact, les 7 couleurs et l'ordre ont été vérifiés ; la tour de purge était activée et les changements T0/T6 présents. Aucune impression n’a été lancée.

**English:** Multi-slot 3MF projects require explicit confirmation that the selected material preset applies to every slot. The original model and its color/painting assignments are not modified; every ordered filament preset and color is verified in the generated G-code. Currently validated for Kobra X with 0.4 mm nozzle only (7-slot offline fixture; up to 19 declared slots). Download-only; multi-slot printer transfer is blocked. Legacy single-filament requests remain compatible.

## Gros projets 3MF en monocouleur (0.6.23-alpha)

Le convertisseur lit les maillages par blocs de 64 Kio et valide le XML au fil de l’eau, sans charger le document entier ni accumuler les modifications en mémoire. Seul l’attribut de peinture `paint_color` reconnu est supprimé ; le reste de chaque document géométrique (coordonnées, triangles, transformations, peinture de supports et de coutures) reste identique octet pour octet. La source et la disposition des plateaux restent inchangées. Le tranchage reste conditionné à la vérification d’un profil et d’un outil uniques dans le G-code. L’annulation est également contrôlée pendant la préparation de la copie.

Les anciennes limites de 32 Mio par document et 96 Mio cumulés disparaissent. Restent les bornes du projet source/décompressé de 512 Mio, du plafond d’import configuré, de l’espace disque, du moteur et du convertisseur : 16 millions de nœuds par document, profondeur 64, élément XML incomplet borné à 1 Mio, préparation de la géométrie à 180 s maximum (contrôle par bloc). Les archives ambiguës, scripts personnalisés refusés, matériaux/textures non reconnus et XML interdit restent bloqués. Le visualisateur du modèle avant tranchage conserve sa limite indépendante de 48 Mio ; il peut donc être indisponible sur un gros projet néanmoins tranchable. Ne pas confondre conversion à mémoire bornée et mémoire requise ensuite par OrcaSlicer.

Validation locale : 154 tests Python, 15 tests JavaScript de transfert ; conversion de trois documents dépassant ensemble les anciennes limites de 96 Mio, correspondance octet pour octet hors peinture, annulation et nettoyage. Tranchage réel OrcaSlicer 2.5.4 d’un cube fermé de 580 800 triangles peints, 290 402 sommets et 52 040 310 octets de XML, sept emplacements source vers un seul profil sur Kobra X et Kobra 4 (buse 0,4 mm). Interface Chromium : import, choix monocouleur, tranchage et téléchargement du G-code confirmé. Validation ARM64 native de l’image et des deux tranchages réels sans réseau dans le conteneur : [CI](https://github.com/mylan52/AnyControl/actions/runs/52335359515). Aucun ordre imprimante, aucun essai physique. APK 1.7.56-alpha inchangé ; mettre à jour uniquement Any Slicer.

**English:** 0.6.23-alpha streams geometry in 64 KiB blocks, validates XML incrementally and removes only recognised colour paint, preserving exact remaining bytes, support/seam paint, source geometry and plate layout. The former 32 MiB individual/96 MiB aggregate mesh limits are removed. A 512 MiB source/expanded-project ceiling, configured import limit, disk availability, bounded pending XML (1 MiB), depth (64), nodes (16 million per member), conversion time (180 s checked per block), and Orca runtime limits remain. The pre-slice mesh viewer has an independent 48 MiB limit. Existing colour/format safety checks and exact G-code validation remain; cancellation is checked during preparation. Local and native ARM64 tests successfully sliced a synthetic 580,800-triangle, seven-slot painted cube in one colour on Kobra X and Kobra 4, preserving the original file. Browser download verified; no actual printer command or physical test. Android 1.7.56-alpha remains compatible.

## Atelier et profils de préchauffage (0.6.22-alpha)

- Avant tranchage : l’ordre global et l’ordre original de chaque plateau sont affichés, y compris les avertissements « Par objet ». Par couche reste le choix automatique ; aucun contrôle de collision n’est désactivé.
- Les emplacements filament sont affichés dans leur ordre d’origine, avec pastille de couleur et nom du profil source si disponibles. Un profil étranger reste informatif et n’est pas appliqué à l’imprimante cible.
- L’atelier signale automatiquement lorsqu’une version du module inférieure à 0.6.22 ou une capacité nécessaire n’est pas confirmée ; il n’invente pas une compatibilité.
- Les résultats et leur historique comparent **les estimations OrcaSlicer** de durée et de masse filament de chaque G-code/plateau indépendamment. Il ne s’agit pas du temps ni de la consommation mesurés sur une impression physique. Une valeur absente ou ambiguë reste inconnue.

### Annulation

Le bouton Annuler le tranchage apparaît pendant la tâche. Il demande l’annulation de cette tâche uniquement, y compris si elle attend le moteur. Le serveur réserve au maximum huit tranchages actifs/en attente, et signale une file pleine (HTTP 429). Il ne tue jamais des processus par nom, ne commande pas d’imprimante et ne touche pas aux autres travaux. Le processus Orca de cette invocation est isolé dans sa propre session. L’annulation désactive les téléchargements de sortie provisoire et aucun archivage n’est effectué après une annulation acceptée. Une archive déjà validée lors d’un précédent tranchage reste intacte ; si le nouveau résultat a déjà été validé, l’annulation est refusée.

`POST /api/jobs/{job_id}/cancel` (Bearer Home Assistant) et `POST /web-api/jobs/{job_id}/cancel` (Ingress admin) retournent `{"id":"…","status":"cancel_requested"}` ou `"cancelled"`. Une demande répétée reste idempotente ; une tâche non active ou déjà terminée renvoie HTTP 409. L’état d’annulation est retrouvé via `GET /api/jobs/{job_id}`, l’atelier et l’historique ; une annulation acceptée est enregistrée, et une tâche interrompue sans confirmation par redémarrage n’est pas présentée comme terminée. La réponse de la requête de tranchage annulée est HTTP 409 avec un message explicite.

### Tous les profils filament compatibles

`GET /api/profiles?machine=<machine exacte>` ajoute `filament_preheat_profiles` : une entrée par profil `filaments`, dans le même ordre, avec `name`, `material`, `nozzle_temperature`, `bed_temperature` (°C) et `bed_type`. La température normale du profil filament épinglé est lue après résolution de son héritage, et non la température initiale ni celle d’un modèle voisin. Les températures restent dans les plafonds du modèle documenté et de l’application ; une plage incohérente, une valeur non unique, une limite inconnue ou une surface non confirmée donnent `null`. Kobra X et Kobra 4 utilisent le PEI texturé de série comme le tranchage. Pour les autres machines, seul un type de plateau exact déclaré et commun est exploité. Aucun profil ni appareil n'est chauffé par cet endpoint, et une température de profil ne constitue pas une confirmation de compatibilité physique du matériau, du plateau, de la buse ou de la bobine.

Les 45 couples machine/buse exacts comportent 415 associations filament vérifiées avec les profils officiels OrcaSlicer 2.5.4 et le paquet Anycubic épinglé. 281 températures de buse et 132 températures de plateau sont déterminables ; 101 associations disposent des deux. Les 415 noms restent présents, même lorsque des températures sont inconnues. Exemple : Kobra X/Kobra 4, PLA 205/60 °C et PETG 230/75 °C ; certains profils ABS/ASA/PVA ont une valeur de buse hors de leur propre plage et ne sont pas proposés comme cible automatique.

### Contrat API complémentaire

- `/health.capabilities` : `slice_cancellation`, `source_filament_profiles`, `plate_metrics`, `filament_preheat_profiles` sont vrais.
- `GET /api/jobs/{job_id}/filament-slots` : `source_profiles` et `source_colors` sont des tableaux ordonnés de longueur `count`, valeurs inconnues à `null`. Le champ précédent `colors` conserve sa sémantique.
- Chaque élément `gcodes` retourne `print_time_seconds` et `filament_used_grams`, estimations du fichier correspondant ou `null`. Les anciens champs et le comportement de tranchage des clients historiques restent inchangés.

Validation locale : 151 tests Python, 15 tests JavaScript, navigateur Chromium ordinateur/mobile avec tranchages réels OrcaSlicer 2.5.4 Kobra X/Kobra 4, deux plateaux et projet peint sept couleurs, affichage des estimations exactes, avertissement de compatibilité simulé et annulation via le bouton. Le scénario réel `tools/web-test/cancel_real_http.py` a annulé un processus Orca actif et une tâche en attente, tout en laissant une troisième tâche produire 167394 octets de G-code avec des estimations de 321 s et 0,64 g. Aucun G-code annulé disponible ni archive créée. Aucun ordre réel à une imprimante.

**English:** 0.6.22-alpha displays the source order per plate, original filament names/colour chips, actual Orca estimates per generated plate and a version/capability warning. Cancellation is scoped to the current job's own process session, handles both queued and running work, prevents cancelled output/archive publication, reports persistent states, and leaves other jobs intact. The eight-job capacity keeps cancellation reachable. Historical API clients remain compatible. The authenticated profile catalogue provides all 415 exact compatible filament associations across 45 machine/nozzle combinations, with nullable normal nozzle/bed targets read from the pinned manufacturer/Orca presets. Unknown surfaces, model limits or inconsistent preset ranges stay null, and no heating operation is exposed. Tested locally with real OrcaSlicer 2.5.4 and desktop/mobile Chromium, including cancellation, unchanged source, and independent plate estimates; no printer commands were sent. 

## Ordre par couche automatique (0.6.21-alpha)

Dans l’atelier web, **Par couche (toutes les pièces ensemble)** est sélectionné automatiquement au démarrage, à l’import d’un STL/3MF et à la reprise d’un modèle depuis l’historique. Chaque nouvelle tâche utilise ce choix, même si la tâche précédente avait choisi « Respecter l’ordre du projet ». Le choix explicite de l’ordre du projet reste disponible avant chaque tranchage ; les plateaux séquentiels détectés et les contrôles de collision sont toujours signalés. Les contrôles de collision ne sont jamais désactivés, seuls les plateaux ciblés sont concernés et les fichiers originaux ne sont pas modifiés. Le résultat doit confirmer l’ordre par couche dans le G-code pour être affiché comme réussi.

Le client web transmet explicitement `print_sequence: "by layer"`. L’API conserve le défaut historique `"project"` lorsqu’un ancien client omet le champ, afin de ne pas changer silencieusement les projets existants.

Validation locale : interface Chromium ordinateur/mobile avec tranchages réels OrcaSlicer 2.5.4 d’un STL et d’un projet 3MF synthétique peint à sept emplacements et deux plateaux (Kobra X et Kobra 4), reprise d’une tâche, réinitialisation à un nouvel import, validation du plateau choisi et du mode monocouleur. Le mode « Respecter l’ordre du projet » a conservé le blocage de collision attendu ; la source 3MF est identique octet pour octet après tranchage. 141 tests Python et 15 tests JavaScript de transfert réussis ; aucune requête d’impression.

**English:** Layer-by-layer printing is automatically selected in the web workshop at startup, each STL/3MF import and each resumed job. Explicit project-order selection remains available. The web client sends the selected order, and successful layer-by-layer results require exact G-code confirmation. Older API clients that omit the option retain the historical project-order default. Collision checks, selected plates and original files are preserved. Local desktop/mobile Chromium and actual OrcaSlicer 2.5.4 slicing verified these behaviors, without printer requests.

## Monocouleur : compatibilité des projets Bambu Studio (0.6.20-alpha)

La fenêtre propose **Conserver les couleurs du modèle** ou **Imprimer en une seule couleur (monocouleur)**. Il s’agit bien d’imprimer avec une seule bobine et sa couleur réelle, pas de transformer le modèle en niveaux de gris. Les valeurs API historiques (`color_mode: "monochrome"`, `monochrome_confirmed`) restent compatibles.

Les projets 3MF Bambu Studio peuvent stocker les réglages de vitesse, accélération et rétraction sous forme de vecteurs par variante de machine ou de qualité, qui ont parfois la même taille que le nombre de filaments. Le convertisseur ne les interprète plus comme des vecteurs de filament à cause de cette coïncidence. Il s’appuie sur les catégories officielles d’OrcaSlicer **2.5.4**, notamment [PrintConfig.cpp](https://github.com/OrcaSlicer/OrcaSlicer/blob/74449c731fb5ebcbb13dd950aa2016feef83a76c/src/libslic3r/PrintConfig.cpp) et [Preset.cpp](https://github.com/OrcaSlicer/OrcaSlicer/blob/74449c731fb5ebcbb13dd950aa2016feef83a76c/src/libslic3r/Preset.cpp), et les définitions de [Bambu Studio 02.09.01.70](https://github.com/bambulab/BambuStudio/blob/56a57d00a591360cf41bf21383915ee5bf357be5/src/libslic3r/PrintConfig.cpp). Les listes de clés sont épinglées au code source et n’incluent aucune valeur d’un projet utilisateur.

Pour un projet Bambu reconnu, les paramètres machine, qualité et filament de la copie temporaire sont repris des **profils Anycubic exacts sélectionnés**, ou laissés aux valeurs par défaut d’Orca lorsque le profil choisi ne définit pas un champ. Les paramètres propres au matériel Bambu, incompatibles avec Orca, sont écartés lorsqu’ils sont identifiés dans le schéma officiel ; ils ne sont ni devinés ni transférés à l’imprimante. Les vecteurs de limites machine restent de leur taille officielle (par exemple mode normal/silencieux). Les macros de machine et paramètres de connexion étrangers ne sont pas repris. Les noms de paramètres inconnus sont indiqués dans l’erreur uniquement lorsqu’ils ont une syntaxe sûre (lettres, chiffres et soulignements) ; aucune valeur du projet n’est exposée. Un script de post-traitement non vide est refusé avant le moteur.

Les contrôles de collision, l’ordre choisi, la géométrie, les peintures de supports/coutures et les dispositions des plateaux du projet original restent inchangés. Le mode monocouleur ne modifie que la copie de tranchage : un seul profil et un seul outil doivent être confirmés dans le G-code. Les limitations de conversion de la version précédente restent applicables (textures non reconnues, changements personnalisés par couche, mélange/dégradé actif, etc.).

Validation locale : projet synthétique peint à trois emplacements exporté avec Orca, enrichi de métadonnées représentatives du **Bambu Lab P2S 0,4 mm / Bambu Studio 02.09.01.70**. Tranchages réels sur Kobra X et Kobra 4 0,4 mm réussis ; paramètres étrangers volontairement différents remplacés par les valeurs exactes de la machine cible, un seul profil PLA, aucune macro étrangère dans le G-code ; source inchangée. Tests navigateur ordinateur/mobile du choix monocouleur, collision par objet puis résolution par couche sur deux plateaux. Aucun ordre réel envoyé.

**English:** 0.6.20-alpha distinguishes filament vectors from machine/process variant vectors using the pinned Orca schema. Bambu Studio 02.09.01.70/P2S projects can be converted to one physical filament/colour using the selected exact Anycubic profiles, without importing foreign hardware limits or macros. Known Bambu-only parameters are discarded in the temporary copy, unknown vectors fail with a sanitized key, and embedded post-processing scripts are rejected. The original geometry and plate layout remain intact; collision and single-tool checks remain active. The API spelling `monochrome` is unchanged.

## Ordre d’impression et choix des couleurs (0.6.19-alpha)

### Collision en impression par objet

Certains projets 3MF ont un réglage global « par couche », mais un ordre « par objet » propre à un ou plusieurs plateaux. OrcaSlicer peut alors bloquer le tranchage (code -63), notamment si les pièces sont trop proches ou trop hautes pour le passage de la tête.

Dans la version 0.6.19-alpha, l’atelier conservait par défaut l’ordre du projet ; depuis 0.6.21-alpha, il sélectionne automatiquement Par couche. Après import, l’ordre par objet détecté reste signalé, avec les plateaux concernés. Si OrcaSlicer détecte une collision, l’erreur explique comment corriger la disposition du modèle ou choisir **Ordre d’impression → Par couche (toutes les pièces ensemble)** avant de relancer. Le choix est visible avant le tranchage et modifiable : pas de nouvelle tentative automatique, et **aucun contrôle de collision n’est désactivé**.

Le mode « Par couche » applique la valeur globale et, uniquement si nécessaire, remplace exactement l’attribut d’ordre des plateaux ciblés dans une copie temporaire du projet. Les autres métadonnées et les autres membres du 3MF restent identiques. Une sélection du plateau 2 ne modifie pas l’ordre individuel du plateau 1 dans la copie ; le fichier original reste intact. Le G-code doit confirmer `print_sequence = by layer` et les plateaux demandés, sinon il est refusé.

### Conserver les couleurs ou passer en monochrome

Si un projet contient plusieurs emplacements filament confirmés, une fenêtre demande de choisir **Conserver les couleurs** ou **Passer en monochrome**. « Plus tard » laisse le tranchage désactivé ; le mode reste visible et modifiable dans les réglages. Le choix de conserver les couleurs conserve la confirmation existante d’appliquer le profil filament sélectionné à tous les emplacements. Le mode monochrome utilise un seul filament : la couleur physique dépend de la bobine réellement chargée.

La conversion monochrome préparée pour le tranchage ne transforme pas le modèle en STL. Elle conserve les objets, composants, géométries, positions, supports/peinture de supports, coutures et plateaux du 3MF. Elle retire uniquement la peinture couleur Orca, remappe les indices filament/outil connus vers l’emplacement unique, réduit les réglages filament au profil exact choisi et réinitialise les caches de séquence couleur. Si un seul plateau est demandé, seul son G-code est généré ; la copie temporaire peut contenir tous les plateaux car la liste filament globale du projet est unique. L’original est préservé et les copies temporaires sont supprimées, y compris si le moteur échoue.

Les changements de filament ou pauses personnalisés par couche, certains ordres de couleur manuels, mélanges/dégradés, textures et matériaux 3MF non reconnus, projets pré-tranchés ou métadonnées incohérentes ne sont pas convertis par approximation. Une erreur explicite invite à ajuster ou exporter le projet dans OrcaSlicer. Les palettes standard sans emplacements filament confirmés ne sont pas silencieusement converties. Les copies temporaires sont bornées (512 Mio source/décompressés) sans extraction de chemins arbitraires ; depuis 0.6.23-alpha la géométrie est traitée par flux et les anciennes limites de 32/96 Mio ne s’appliquent plus.

Le G-code monochrome est vérifié : un seul identifiant de profil filament exact, vecteurs couleur/type/température uniques, aucun outil secondaire ou changement de couleur exécutable reconnu. L’aperçu après tranchage reflète le G-code effectivement généré, pas simplement le modèle d’origine décoloré. Ces vérifications numériques ne garantissent pas la sécurité physique ni la compatibilité des bobines/accessoires.

**API (accès Bearer ou Ingress administrateur) :**

- `GET /api/jobs/{job_id}/print-sequence` ou `GET /web-api/jobs/{job_id}/print-sequence` : ordre global et ordre par plateau, lorsque présents.
- `POST /api/jobs/{job_id}/slice` : `print_sequence: "project"` (défaut, préserve le projet) ou `"by layer"` (choix explicite).
- `color_mode: "keep"` (défaut historique, confirmation multi-emplacements toujours nécessaire) ou `"monochrome"` (choix explicite). Le résultat indique `source_filament_slot_count`, `filament_slot_count`, `color_mode`, `monochrome_confirmed`, `print_sequence_requested`, `print_sequence_confirmed` et les plateaux dont l’ordre a été modifié dans la copie.
- Les capacités `print_sequence_override` et `color_mode` sont annoncées dans `GET /health` et `GET /api/profiles`. Les anciennes demandes API sans ces champs restent compatibles et ne changent pas automatiquement l’ordre ni les couleurs ; le client web indique explicitement les choix affichés.

Tests locaux OrcaSlicer 2.5.4 : reproductions du blocage séquentiel sur un 3MF synthétique peint à sept emplacements et deux plateaux ; résolution explicite par couche, sans modification de l’original, sur plateau 2 seul et sur tous les plateaux. Conservation des sept couleurs (Kobra X 0,4 mm) et monochrome (Kobra X et Kobra 4, 0,4 mm) vérifiées en tranchage réel ; conversions 2 et 19 emplacements vers un seul profil PETG également réussies sur Kobra X 0,4 mm. Cas de changement personnalisé par couche refusé avant le moteur. Tests navigateur ordinateur/mobile du dialogue de choix, du blocage puis correction de collision, de la sélection du plateau et de l’aperçu existant ; aucun appel imprimante réel.

**English:** 0.6.19-alpha explicitly asks users to keep the original colours or slice in monochrome when multiple confirmed filament slots are present. The original 3MF and geometry/plate layout are preserved; temporary monochrome conversion removes Orca colour paint and remaps known filament indices, verifies one exact preset and no secondary tool, and rejects unsupported custom tool changes, mixed gradients or ambiguous materials. A sequential print-by-object collision is reported with an actionable option to switch selected plates to print-by-layer. The original print order is preserved by default, collision checks remain enabled, and output must confirm the requested order. Actual offline Orca tests covered painted 2/7/19-slot projects and selected/all plates; no physical printer command was issued.

## Tranchage multi-plateaux

Le service utilise l'option officielle OrcaSlicer `--slice 0` pour trancher tous les plateaux d'un projet 3MF. Chaque fichier `plate_N.gcode` est indexé dans les métadonnées du travail ; l'application Android affiche ensuite la liste, demande quel plateau préparer, puis permet de basculer vers un autre plateau sans relancer le tranchage. Les fichiers restent séparés : ils ne sont jamais concaténés dans un G-code unique. Le fonctionnement doit être validé sur un projet 3MF multi-plateaux réel avec le profil de l'imprimante cible avant toute impression. Attention : les opérations de transformation préparées dans l'aperçu Android exportent un maillage aplati et peuvent supprimer la répartition des plateaux ; l'application affiche un avertissement et recommande de trancher le 3MF original sans transformation pour conserver sa structure.

## Tests et limites

Le workflow GitHub, déclenché manuellement (`workflow_dispatch`), construit l'image **linux/arm64**, lance l'API, vérifie l'authentification, importe un STL, exécute OrcaSlicer avec le profil Kobra X, puis vérifie et télécharge un G-code non vide. Ce test sous émulation ARM64 valide le logiciel et son API, mais ne remplace pas le test sur le Raspberry Pi 5 réel.

Avant toute impression réelle, vérifier dans OrcaSlicer les dimensions, le plateau, le filament, les températures, le start/end G-code et les macros propres au firmware de l'imprimante. Le premier lancement doit être surveillé. Aucun test CI ne peut valider la mécanique, le firmware ou la connexion physique à la Kobra X.


## Mises à jour automatiques depuis GitHub

La version actuelle confie les mises à jour du conteneur à Home Assistant Supervisor ; le serveur n’exécute plus l’ancien processus d’auto-mise à jour GitHub. Les données de travail restent dans `/share/kobra_slicer`.

Options conservées pour compatibilité avec les installations anciennes (l’auto-updater n’est pas démarré par le script actuel) :
- `auto_update` : option historique désactivée par défaut ; elle ne déclenche pas l’ancien auto-updater dans la version actuelle.
- `github_token`, `update_branch` et `update_interval_hours` : options historiques non utilisées par le démarrage actuel.
- `max_upload_mb` : taille maximale d'un modèle (200 Mo par défaut, plage autorisée de 1 à 2000 Mo). La fréquence de mise à jour est limitée à 1–168 heures.

Ne jamais exposer le port 8098 sur Internet. Le jeton GitHub n’est pas requis pour le fonctionnement courant du slicer.

### Disposition et sélection d’un plateau

Le JSON de `POST /api/jobs/{job_id}/slice` accepte `arrange` (booléen, par défaut `true`) et `plate` (0 pour tous, 1–99 pour un plateau). Avec `arrange: false`, le moteur reçoit `--arrange 0` sans repositionnement Z forcé. Une sélection précise échoue si les fichiers G-code ne correspondent pas exclusivement au numéro demandé. La réponse confirme `arrange` et `requested_plate`; `GET /health` expose `capabilities.arrangement_option` et `capabilities.selective_plate`. Les profils Any Control restent appliqués au projet.
