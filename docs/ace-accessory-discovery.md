# Affichage dynamique ACE — Any Control 1.7.41-alpha

Les tuiles des profils Kobra X, Kobra 4, Kobra 3 et Kobra S1 (versions Combo ou non) montrent la machine seule, puis l'accessoire confirmé par Home Assistant. Chaque ACE Pro ou ACE 2 Pro détecté possède sa propre miniature et son nom. Plusieurs boîtiers sont regroupés par type, sans supposer un maximum de quatre couleurs. Le changeur intégré de la Kobra X est indiqué séparément : il n'est pas assimilé à un ACE 2 Pro externe.

- L'analyse lit les registres appareils/entités et l'association directe `via_device_id`, vérifie fabricant, modèle et propriété des entités. Lorsqu'ils sont fournis, les identifiants Anycubic de l'appareil enfant et du parent doivent être cohérents (`<serial>_ace0`, `<serial>_ace1`, etc.). Une modification uniquement cosmétique du parent ou des noms ne suffit pas à réattribuer un accessoire. Une association contradictoire est signalée ambiguë.
- Une entité ACE spécifique activée (capteur de l'emplacement chargé, d'une bobine, d'humidité, de température ou de séchage) doit répondre à un GET d'état avec une valeur disponible : les unités enregistrées d'avance ou indisponibles ne reçoivent pas de miniature. Les valeurs `Empty` et `None` sont des lectures valides des emplacements. Le type vient du modèle déclaré par le registre, pas du préfixe de l'entité ni du nom choisi par l'utilisateur.
- Un profil non lié reste explicitement non vérifié. L'ancien profil Kobra X ne peut être reconnu que par le propriétaire exact de son capteur d'état déjà configuré dans l'application. Aucun autre profil non lié n'est automatiquement deviné ni réattribué.
- Les appareils liés d'une même instance et des mêmes identifiants d'accès partagent une lecture du registre, puis seules les entités enfants pertinentes sont consultées en lecture seule. La détection se lance à l'ouverture, à l'actualisation et lors de l'ajout/association ou sélection d'un profil. Les résultats restent en mémoire, ne sont pas importés d'une sauvegarde, et disparaissent en mode hors ligne. Les résultats d'une configuration modifiée sont ignorés.
- Les images marketing Combo du catalogue ne sont plus imposées dans les tuiles réelles. La Kobra 3 V2 et la Kobra 3 Max (non V2) possèdent chacune une vue autonome dérivée de l'illustration Combo de ce même modèle (sans le boîtier externe ni ses tubes) ; aucun modèle V2 ou autre n'est substitué à la Kobra 3 Max.
- L'état affiché traduit ce que Home Assistant expose, pas une preuve indépendante de connexion physique. Le temps de mise à jour des capteurs et d'identification du modèle dépend de l'intégration. L’application n’effectue aucune modification de l'association Home Assistant, aucune commande au boîtier ni à l'imprimante.

## Sources techniques

Intégration [anycubic_ha_local](https://github.com/chrisfore/anycubic_ha_local) : [entity.py](https://github.com/chrisfore/anycubic_ha_local/blob/main/custom_components/anycubic/entity.py), [const.py](https://github.com/chrisfore/anycubic_ha_local/blob/main/custom_components/anycubic/const.py) et [coordinator.py](https://github.com/chrisfore/anycubic_ha_local/blob/main/custom_components/anycubic/coordinator.py). Les identifiants 40001 et 40002 correspondent à ACE Pro et ACE 2. La Kobra X déclare son changeur intégré avec l'identifiant de boîte -1. Le registre peut contenir un appareil ACE 2 avant même qu'un boîtier ait été détecté. L’intégration conserve également les appareils déjà vus : l’état disponible doit être interprété comme signalé par Home Assistant et non comme garantie électrique ou mécanique.

## Miniatures

Détourage assisté par génération d'image, à partir de ces photographies officielles de produit ; contrôlées sur un fond sombre, converties en WebP RGBA 320×320 et intégrées hors ligne :

- `accessory_ace_pro.webp` : [Anycubic UK ACE Pro](https://uk.anycubic.com/cdn/shop/files/ACE_Pro_for_SI_3.png?v=1742802144&width=640).
- `accessory_ace_2_pro.webp` : [Anycubic Global ACE 2 Pro](https://cdn.shopify.com/s/files/1/0245/5519/2380/files/ACE_2_Pro_0e2061cb-791b-4d79-b372-019fcf37387f.jpg?v=1776047805&width=640).

Les vues `printer_kobra_3_max_bare.webp` et `printer_kobra_3_v2_bare.webp` dérivent respectivement de `printer_kobra_3_max_combo.webp` et `printer_kobra_3_v2_combo.webp` du catalogue existant, retouchées pour ne conserver que la machine.

Les tests automatisés couvrent les deux générations, les modèles Combo, plusieurs unités, l'indisponibilité des appareils préenregistrés, le changeur intégré, les associations contradictoires, les entités désactivées et une vraie lecture WebSocket/GET sur serveur simulé. Aucun essai physique n'est réalisé par l'application de développement.
