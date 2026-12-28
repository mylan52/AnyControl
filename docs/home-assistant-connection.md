# Connexion Home Assistant indépendante (1.7.51-alpha)

Cette version traite l'authentification de l'application Android auprès de Home Assistant elle-même, distincte du slicer. L'état du navigateur, de l'interface Ingress ou des imprimantes ne suffit pas à confirmer la connexion du téléphone.

Défauts reproductibles du code précédent :
- Les préférences globales pouvaient être incomplètes alors que le profil actif contenait la paire d'identifiants valide. La connexion globale ne récupérait pas cette paire.
- Une adresse HA copiée avec le suffixe /api/ était rejetée.
- Une réponse HTML HTTP 200 pouvait être prise pour une API HA fonctionnelle. À l'inverse, le statut HA restait en attente pendant toutes les lectures de capteurs, ou le statut de l'imprimante pouvait être confondu avec une panne HA.
- Le bouton Tester/actualiser ne remplaçait pas une actualisation déjà en attente.

Les modifications :
- Adresse d'origine explicite (HTTP privé/Tailscale, HTTPS public permis), ou racine exacte /api/. Ni chemin Ingress, ni identifiants dans l'URL, ni HTTP public, ni port implicite ajouté ou modifié. Les paramètres précédemment sauvegardés sont conservés sans valeur spécifique préremplie. La comparaison d'identité considère les ports HTTP/HTTPS par défaut équivalents, sans réécrire l'adresse déclarée.
- Récupération du cache global depuis le seul profil actif unique si la paire complète provient du profil et ne contredit aucun identifiant global restant. Un conflit exige un choix explicite : aucune fusion de deux paires ni substitution d'une adresse. Un profil local incomplet peut être sélectionné et réparé, sans lancer de connexion ou commandes pour ce profil.
- Depuis Réglages ou la carte de statut : modifier l'adresse/le jeton, reprendre la connexion enregistrée du profil actif, tester les champs sans les enregistrer, puis enregistrer explicitement. Les champs restent accessibles hors ligne ; les tests réseau y sont bloqués. Jeton masqué et stockage chiffré existant.
- Le test est une requête GET authentifiée vers la racine /api/ et exige le marqueur JSON exact « API running. ». Pas de redirection, certificat ignoré, recherche automatique de port, ni fuite du jeton dans le diagnostic.
- Messages distincts : configuration vide ou incohérente, jeton refusé 401/403, redirection, API absente 404, serveur/proxy 5xx, réponse HTML, DNS, refus réseau, délai, TLS.
- L'état HA passe à connecté dès sa réponse authentifiée ; les entités se chargent ensuite indépendamment avec délais bornés. Aucun contrôle imprimante n'est activé par le seul test HA. Une entité indisponible ne rend pas HA déconnecté. Une actualisation forcée invalide les callbacks anciens. Les autres profils conservent leurs contrôles de statut indépendants.

Les tests utilisent des adresses d'exemple et des jetons fictifs uniquement. La connexion sur le téléphone réel, le réseau Tailscale, le certificat et la validité du vrai jeton ne sont pas confirmés par ces tests.
