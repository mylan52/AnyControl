# Configuration automatique des imprimantes — Any Control 1.7.35-alpha

Dans **Accueil → Mes imprimantes → +**, choisis le modèle et la connexion Home Assistant. À l'ajout, Any Control lit les registres appareils/entités de Home Assistant via son WebSocket authentifié. Aucun service d'impression, de chauffage ou de déplacement n'est appelé par la découverte.

- Un appareil Anycubic correspondant et non associé : enregistrement automatique de ses entités par identifiant de registre.
- Plusieurs appareils du même modèle : sélection explicite de l'appareil (nom et fin de son identifiant).
- Aucun appareil, accès refusé ou réseau indisponible : le profil reste enregistré ; réessaie plus tard.
- Une entité absente, désactivée, déjà associée, ou plusieurs entités candidates pour une fonction : pas d'affectation automatique pour cette fonction.
- Pour un profil existant (notamment une Kobra 4 déjà ajoutée) : menu de la tuile ou **Réglages → Gérer plusieurs imprimantes / profils → Détecter automatiquement les entités**. La configuration manuelle reste disponible pour la télémétrie ; si elle modifie l'association, une nouvelle détection est nécessaire pour activer les commandes.

Les profils associés affichent leur état, progression, températures, temps restant, fichier, consommation et ventilateurs selon les entités disponibles. Pause, reprise, arrêt (avec confirmation), éclairage, réglage des ventilateurs en %, et capture caméra sont proposés seulement pour les fonctions identifiées. Chaque commande utilise le profil choisi et revérifie l'appartenance de l'entité au registre avant envoi. Depuis 1.7.36-alpha, tous les profils affichent les mêmes cinq onglets et les mêmes sections. Les commandes détectées apparaissent dans Impression et Caméra ; les fonctions non prises en charge restent visibles mais grisées. La bibliothèque, la galerie et les outils locaux restent accessibles. Le profil Kobra X historique conserve ses commandes spécifiques. Les nouvelles machines n'utilisent jamais les identifiants fixes de cette interface. La surveillance avancée, le slicer Kobra X, l'envoi G-code, et les accessoires ACE ne sont pas migrés à un autre modèle par la seule découverte. L'envoi G-code à une instance partagée est bloqué si la cible n'est pas vérifiable.

**Validation :** les tests JVM utilisent des appareils fictifs et un serveur WebSocket local. Ils ne constituent pas une validation sur une Kobra X ou une Kobra 4 réelle. Une intégration Anycubic fonctionnelle et un jeton Home Assistant autorisé à lire les registres sont nécessaires. Si des entités sont absentes du registre, l'application ne les crée pas dans Home Assistant.

Sources : [API WebSocket Home Assistant](https://developers.home-assistant.io/docs/api/websocket/) et [intégration Anycubic LAN](https://github.com/chrisfore/anycubic_ha_local).

## English
When a printer is added, Any Control reads Home Assistant's device/entity registries and binds a uniquely matched Anycubic device by registry ID, not by sharing Kobra X entity prefixes. Identical models require an explicit choice. Missing/disabled/ambiguous entities are left unconfigured; existing profiles can use the same discovery action from Manage printers. Each mapped command checks current profile and entity ownership. Manual telemetry remains available. Legacy Kobra X-only features are not automatically transferred to another printer. Unit tests and the local mock WebSocket do not validate real hardware.


## 1.7.37-alpha — fonctions compatibles sur les profils associés

- Le service de surveillance suit **l’imprimante sélectionnée**, si un capteur d’état est associé. Il vérifie l’appareil et les entités dans le registre Home Assistant avant les relevés. Un changement de profil arrête la surveillance ; active-la sur la nouvelle machine. Il ne lance aucune commande automatique sur les profils associés.
- Le diagnostic, l’historique et les statistiques sont accessibles. Les graphiques de température n'utilisent que les relevés Celsius ; les exports et l’effacement concernent uniquement l’imprimante sélectionnée. Une transition vers idle nécessite 100 % de progression pour compter une fin, en l’absence d’un état explicite de fin.
- La maintenance s’appuie sur les observations ou un capteur de durée écoulée associé, avec des rappels généraux indicatifs et modifiables. Utiliser en priorité le manuel du constructeur ; les procédures de graissage propres à la Kobra X ne sont pas transférées.
- Les alertes, l’analyse IA locale, le timelapse et les scénarios d’éclairage utilisent la caméra et les lumières de la machine sélectionnée si ces entités sont confirmées. Les modes de vitesse sont limités aux choix effectivement annoncés par le sélecteur Home Assistant.
- Le stock utilise les débits de filament en grammes uniquement quand une bobine a été associée à ce profil et que le fichier en cours est connu. Les diminutions momentanées du capteur (rétractions) n’entraînent pas un double débit.
- Au premier démarrage ou à l’ouverture d’un profil déjà associé après mise à jour, les nouveaux rôles certains sont recherchés automatiquement sans réaffecter un appareil à une autre machine.

**Limites confirmées :** [l’intégration Anycubic LAN](https://github.com/chrisfore/anycubic_ha_local/blob/main/custom_components/anycubic/const.py) réserve le lancement de fichiers et le préchauffage au repos aux modèles S1/S1 Max ; la Kobra 4 (20028) n’en fait pas partie. Elle expose une caméra et son éclairage si le périphérique est présent, mais pas de lumière d’enceinte pour un modèle ouvert. Le bundle officiel [OrcaSlicer v2.5.4](https://github.com/OrcaSlicer/OrcaSlicer/tree/v2.5.4/resources/profiles/Anycubic/machine) utilisé par le serveur ne contient pas de profil machine Kobra 4. Le tranchage et l’envoi de G-code restent donc bloqués pour cette machine, au lieu de réutiliser un profil incorrect. Le refroidissement automatique des profils associés reste désactivé. Les tests JVM vérifient la logique avec des données fictives, pas le pilotage réel.

### Préchauffage intelligent (1.7.47-alpha)

Le menu est accessible aux modèles FDM identifiés. Le bouton « Préparer le tranchage » enregistre uniquement les températures du profil machine pour son prochain tranchage. Le filament sélectionné reste inchangé.

L’intégration Anycubic LAN n’annonce officiellement le préchauffage au repos que sur les Kobra S1 et S1 Max (voir [coordinator.py](https://github.com/chrisfore/anycubic_ha_local/blob/main/custom_components/anycubic/coordinator.py) et [const.py](https://github.com/chrisfore/anycubic_ha_local/blob/main/custom_components/anycubic/const.py)). Sur les autres modèles FDM identifiés, notamment Kobra X et Kobra 4, le bouton « Préchauffer via HA » reste désactivé tant que l’utilisateur n’a pas confirmé avoir réellement chauffé cette imprimante au repos via Home Assistant. Il utilise exactement les mêmes services standard de Home Assistant, sans contourner le refus éventuel de l’intégration. Pas d’accès LAN direct ni de test automatique.

Le profil doit être associé à l’appareil Anycubic exact ; les rôles buse, plateau, état et impression en cours sont contrôlés dans le registre. Il faut confirmer le chauffage, être connecté, au repos et disposer des deux limites valides. Une erreur ou un changement de profil annule le reste des écritures sans relance automatique. Aucun test de chauffe réelle n’a été réalisé par le développeur ; une consigne acceptée ne prouve pas une hausse de température. Les préréglages sont indicatifs.
