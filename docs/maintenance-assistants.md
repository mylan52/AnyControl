# Assistants de maintenance (1.7.49-alpha)

Depuis le tableau de bord, les commandes « Préchauffage intelligent », « Débouchage de la buse » et « Retirer une pièce oubliée » sont aussi accessibles depuis la recherche de fonctions.

- Préchauffage : sélectionner explicitement buse seule, plateau seul ou les deux. Seuls les contrôles sélectionnés sont requis, validés et envoyés. La préparation du tranchage n'ajuste que les préférences choisies ; elle n'active pas les chauffages. Un contrôle HA de consigne exige toujours identité du modèle et de l'appareil, registre des entités propriétaires, imprimante au repos, limites Celsius actuelles, confirmation utilisateur et verrou des commandes sensibles. Sur un modèle sans support natif confirmé, l'utilisateur doit confirmer avoir déjà réussi l'opération avec les commandes HA normales à l'arrêt ; le refus HA reste bloquant.
- Débouchage : aide manuelle basée sur les plages normales de filament Anycubic (en °C : PLA/PLA+ 190–230, PETG 230–250, TPU 210–230, ABS 220–240). Le filament réellement coincé, les températures permises, les ventilateurs (dissipateur et pièce) et l'absence de défaut doivent être confirmés sur place. L'assistant n'utilise ni extrusion ni déplacement ni nettoyage automatique. Il ne chauffe que la buse, et vérifie aussi la mesure réelle de la buse (Celsius) et le registre avant toute commande ; aucune chauffe d'un filament inconnu ou mélangé. Si la température est anormale, action annulée. Les températures proposées sont des valeurs normales d'impression, pas des procédures constructeur de nettoyage haute température. Contrôler sur la machine et annuler sa chauffe à la fin.
- Retrait d'une pièce oubliée : uniquement requêtes en lecture. Les entités du même appareil pour état, impression, consignes et températures mesurées de la buse et du plateau doivent toutes être vérifiées. Indicateur froid = deux consignes à 0, deux mesures <=35 °C, imprimante au repos. Ce seuil est une indication conservatrice, non une garantie de sécurité : attendre la température ambiante, arrêter la machine, vérifier les surfaces et suivre le manuel pour un plateau amovible. Aucun chauffage, mouvement, raclage ou relance automatique.

Sources fabricant :
- [Plages PLA, PETG, TPU et ABS](https://store.anycubic.com/blogs/3d-printing-guides/how-to-load-unlaod-filament-on-3d-printer)
- [PLA+](https://store.anycubic.com/products/pla-plus-filament)
- [Kobra X – obstruction de la tête](https://wiki.anycubic.com/en/fdm-3d-printer/anycubic-kobra-x/kobra-x-abnormal-printhead-clogging)
- [Kobra X – ventilation du dissipateur](https://wiki.anycubic.com/en/fdm-3d-printer/anycubic-kobra-x/hotend-cooling-fan)
- [Kobra X – guide d'utilisation](https://wiki.anycubic.com/de/fdm-3d-printer/anycubic-kobra-x/quick-start-guide)

Les tests simulent les états et le registre de Home Assistant ; aucun matériel n'a reçu de commande durant le développement.
