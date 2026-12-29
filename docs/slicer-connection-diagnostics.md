# Rétablissement de connexion Android (1.7.50-alpha)

Le module 0.6.15-alpha conserve les API Android directes /health, /api/machines et /api/profiles?machine=… sur le port TCP 8098. L'interface Home Assistant Ingress utilise les routes /web-api/… et la session administrateur du navigateur : une interface Ingress fonctionnelle ne prouve donc pas que le téléphone atteint l'API directe ni que le module peut valider son jeton HA.

Problèmes concrets constatés dans l'ancien code Android :
- La configuration du slicer était accessible seulement après la réussite du chargement des profils, ce qui empêchait de réparer une adresse inaccessible depuis l'application.
- Un échec HTTP de profils était présenté comme une demande de mise à jour, même lorsque le module refusait le jeton ou n'arrivait pas à joindre HA.
- Le port 8098 hérite du schéma HTTPS de l'adresse HA alors que la commande du module standard lance Uvicorn en HTTP. Ce port ne partage pas automatiquement la terminaison TLS du proxy HA.
- Le réglage du slicer enregistrait une adresse calculée implicitement comme si c'était une adresse fixe ; elle pouvait donc rester obsolète lors d'un changement d'adresse HA. Les anciennes adresses enregistrées dont l'origine est inconnue sont conservées sans modification. L'utilisateur peut choisir explicitement le mode automatique dans le nouveau panneau. Une adresse slicer invalide bloquait de plus la sélection du profil HA.

Depuis l'onglet **Slicer → Connexion au slicer · configurer / tester**, l'adresse automatique reste visible (adresse IPv4 privée/Tailscale de Home Assistant, port HTTP 8098). L'utilisateur peut enregistrer une adresse privée/Tailscale explicite ou laisser le champ vide pour revenir à l'automatique. Les réglages sont synchronisés avec le profil actif et sa sauvegarde chiffrée. Les adresses explicites HTTPS restent possibles ; jamais de contournement du certificat TLS ni redirection. Aucun jeton supplémentaire ni accès Ingress forcé.

Le diagnostic en lecture seule vérifie séparément l'API HA avec le jeton actif, la santé du module direct sans jeton, puis l'inventaire ou les profils exacts du modèle/buse avec cette authentification. Les résultats distinguent refus de jeton, configuration ha_api_url du module invalide, module incapable de contacter HA, profil exact absent, erreur de protocole TLS, délai, transport et réponse non conforme. Les détails bruts du serveur et les jetons ne figurent pas dans les messages d'erreur. L'authentification n'est jamais contournée et l'état « connecté » des réglages de tranchage reste conditionné à la réussite du profil exact.

À vérifier si la connexion reste impossible : activation de Tailscale sur le téléphone, adresse IPv4/port direct du Raspberry Pi, état du module, et option ha_api_url de l'add-on pointant sur la véritable API de l'instance HA qui a délivré le jeton. L'application ne modifie pas cette option distante.

Tests JVM et serveur HTTP simulé uniquement ; aucun jeton réel ni commande physique ni test sur téléphone connecté n'ont été utilisés.

Les installations neuves n'ont plus aucune adresse réseau préremplie. Les valeurs Home Assistant, slicer et Ollama déjà enregistrées sont conservées ; aucune translation de port propre à une installation n'est effectuée. Le mode automatique est calculé uniquement depuis l'adresse HA enregistrée lorsque le slicer n'a pas d'adresse enregistrée.
