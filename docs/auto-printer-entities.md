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
