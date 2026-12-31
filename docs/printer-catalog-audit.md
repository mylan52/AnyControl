# Audit du catalogue Anycubic

Comparaison des références historiques et actuelles (décembre 2026) avec les listes et manuels du fabricant :
- [Wiki FDM](https://wiki.anycubic.com/en/fdm-3d-printer/f-d-m), [anciens modèles](https://wiki.anycubic.com/en/fdm-3d-printer/older-model).
- [Catalogue FDM](https://store.anycubic.com/collections/fdm-printer), [catalogue résine](https://store.anycubic.com/collections/resin-3d-printer), [modèles en fin de vie](https://store.anycubic.com/collections/end-of-life).
- [Manuels résine](https://store.anycubic.com/pages/resin-user-manual), [table d'extensions de fichiers par modèle](https://help.anycubic.com/en/resin-3d-printer/photon-mono-m5s-pro/usb-recognition-issue).

Le catalogue ajoute 29 références historiques et actuelles, portant la liste à 72.
Une référence commercialisée et sélectionnable **ne garantit pas** la prise en charge par Home Assistant, la commande LAN ni l'existence d'un profil de tranchage : ces capacités sont séparées. Les imprimantes à résine ne sont pas assimilées à une machine FDM. Une machine sans vue exacte contrôlée reçoit une silhouette neutre, jamais la photo d'une autre machine.

| Identifiant | Modèle | Source officielle |
|---|---|---|
| kobra_3_v2 | Kobra 3 V2 | [Wiki](https://wiki.anycubic.com/en/fdm-3d-printer/kobra-3-v2-combo) |
| kobra_3_max | Kobra 3 Max (distinct de V2) | [Wiki](https://wiki.anycubic.com/en/fdm-3d-printer/kobra-3-max) |
| kossel | Kossel | [Firmware Anycubic Kossel](https://github.com/ANYCUBIC-3D/ANYCUBIC_Kossel_Source_Code) |
| 4max | 4Max | [Présentation Anycubic](https://www.youtube.com/watch?v=0CpwlMBPo_U) |
| photon_x | Photon X (distinct de Mono X) | [Table des formats](https://help.anycubic.com/en/resin-3d-printer/photon-mono-m5s-pro/usb-recognition-issue) |
| photon_mono_m5 | Anycubic Photon Mono M5 | [Produit Anycubic](https://store.anycubic.com/products/photon-mono-m5) |
| photon_m3 | Anycubic Photon M3 | [Produit Anycubic](https://store.anycubic.com/products/photon-m3) |
| photon_mono_x_6k | Anycubic Photon Mono X 6K | [Produit Anycubic](https://store.anycubic.com/products/photon-mono-x-6k) |
| photon_mono_sq | Anycubic Photon Mono SQ | [Produit Anycubic](https://store.anycubic.com/products/photon-mono-sq) |
| photon_mono_se | Anycubic Photon Mono SE | [Produit Anycubic](https://store.anycubic.com/products/photon-mono-se-lcd-3d-printer) |
| photon_d2 | Anycubic Photon D2 | [Produit Anycubic](https://store.anycubic.com/products/photon-d2-dlp-3d-printer) |
| photon_ultra | Anycubic Photon Ultra | [Produit Anycubic](https://store.anycubic.com/products/photon-ultra) |
| photon_mono | Anycubic Photon Mono | [Produit Anycubic](https://store.anycubic.com/products/photon-mono-resin-3d-printer) |
| photon_zero | Anycubic Photon Zero | [Produit Anycubic](https://store.anycubic.com/products/anycubic-photon-zero) |
| photon_s | Anycubic Photon S | [Produit Anycubic](https://store.anycubic.com/products/anycubic-photon-s) |
| photon_original | Anycubic Photon | [Produit Anycubic](https://store.anycubic.com/products/anycubic-photon-3d-printer) |
| chiron | Anycubic Chiron | [Produit Anycubic](https://store.anycubic.com/products/anycubic-c-3d-printer) |
| mega_x | Anycubic Mega X | [Produit Anycubic](https://store.anycubic.com/products/mega-x) |
| mega_pro | Anycubic Mega Pro | [Produit Anycubic](https://store.anycubic.com/products/mega-pro) |
| mega_zero_2 | Anycubic Mega Zero 2.0 | [Produit Anycubic](https://store.anycubic.com/products/mega-zero-2-0-fdm-3d-printer) |
| mega_zero | Anycubic Mega Zero | [Produit Anycubic](https://store.anycubic.com/products/mega-zero) |
| mega_se | Anycubic Mega SE | [Produit Anycubic](https://store.anycubic.com/products/mega-se) |
| i3_mega_s | Anycubic i3 Mega S | [Produit Anycubic](https://store.anycubic.com/products/anycubic-i3-mega-s) |
| i3_mega | Anycubic i3 Mega | [Produit Anycubic](https://store.anycubic.com/products/anycubic-i3-mega) |
| 4max_pro_2 | Anycubic 4Max Pro 2.0 | [Produit Anycubic](https://store.anycubic.com/products/4max-pro-2-0) |
| 4max_pro | Anycubic 4Max Pro | [Produit Anycubic](https://store.anycubic.com/products/anycubic-4max-pro-3d-printer) |
| 4max_metal | Anycubic 4Max Metal | [Produit Anycubic](https://store.anycubic.com/products/4max-metal) |
| kossel_plus | Anycubic Kossel Plus | [Produit Anycubic](https://store.anycubic.com/products/anycubic-kossel-3d-printer) |
| predator | Anycubic Predator | [Produit Anycubic](https://store.anycubic.com/products/anycubic-predator-fdm-printer) |

Les Kobra 3 V2 et 3 Max utilisent leurs vues locales spécifiques existantes. Les alias commerciaux d'une même machine (p. ex. Photon Mono X 6K Limited Edition) convergent vers la même référence.
L'assistant de sélection reconnaît le nom ou identifiant exact même avec espaces, tirets, casse et ponctuation variables ; il refuse d'inférer une référence à partir d'un fragment ambigu. Les profils existants gardent leur identifiant enregistré ; les noms personnalisés non reconnus exigent la sélection explicite du modèle.

## Vues locales validées

Les vues suivantes sont dérivées des photographies fabricant référencées, avec fond transparent et plateau vide. Les détails hors fonction (logos, petits éléments) peuvent différer ; ces illustrations ne sont pas des références dimensionnelles. La vue 4Max Metal a été rejetée (marquage erroné), sa tuile garde la silhouette neutre.

| Modèle | Image fabricant | Fichier local |
|---|---|---|
| Anycubic 4Max Pro | [Photo source](https://cdn.shopify.com/s/files/1/0245/5519/2380/products/4MAX_PRO_14.jpg?v=1558417974) | `printer_4max_pro.webp` |
| Anycubic 4Max Pro 2.0 | [Photo source](https://cdn.shopify.com/s/files/1/0245/5519/2380/products/4MaxPro2.0_5.jpg?v=1638072545) | `printer_4max_pro_2.webp` |
| Anycubic Chiron | [Photo source](https://cdn.shopify.com/s/files/1/0245/5519/2380/products/Chiron_1_02b0c109-e795-47ce-9b7b-585e5c9c0bab.jpg?v=1770001967) | `printer_chiron.webp` |
| Anycubic i3 Mega S | [Photo source](https://cdn.shopify.com/s/files/1/0245/5519/2380/products/MegaS_4.jpg?v=1659687587) | `printer_i3_mega_s.webp` |
| Anycubic i3 Mega | [Photo source](https://cdn.shopify.com/s/files/1/0245/5519/2380/products/Mega_8.jpg?v=1558405691) | `printer_i3_mega.webp` |
| Anycubic Mega X | [Photo source](https://cdn.shopify.com/s/files/1/0245/5519/2380/products/02_a61d20a1-1be3-43c0-bcd4-f205bd6dfc2c.jpg?v=1654067392) | `printer_mega_x.webp` |
| Anycubic Mega Pro | [Photo source](https://cdn.shopify.com/s/files/1/0245/5519/2380/products/MegaPro_4.jpg?v=1654067661) | `printer_mega_pro.webp` |
| Anycubic Mega Zero | [Photo source](https://cdn.shopify.com/s/files/1/0245/5519/2380/products/01_2c17504f-5954-4f7c-a230-060f528aa333.jpg?v=1581935544) | `printer_mega_zero.webp` |
| Anycubic Mega Zero 2.0 | [Photo source](https://cdn.shopify.com/s/files/1/0245/5519/2380/products/MegaZero2_1.jpg?v=1638072764) | `printer_mega_zero_2.webp` |
| Anycubic Mega SE | [Photo source](https://cdn.shopify.com/s/files/1/0245/5519/2380/products/MegaSE_6.jpg?v=1635318223) | `printer_mega_se.webp` |
| Anycubic Kossel Plus | [Photo source](https://cdn.shopify.com/s/files/1/0245/5519/2380/products/Kossel_Plus_1.jpg?v=1558420052) | `printer_kossel_plus.webp` |
| Anycubic Predator | [Photo source](https://cdn.shopify.com/s/files/1/0245/5519/2380/products/Predator_1.jpg?v=1562731178) | `printer_predator.webp` |
| Anycubic Photon Mono M5 | [Photo source](https://cdn.shopify.com/s/files/1/0245/5519/2380/files/PhotonM5_1.jpg?v=1770001480) | `printer_photon_mono_m5.webp` |
| Anycubic Photon M3 | [Photo source](https://cdn.shopify.com/s/files/1/0245/5519/2380/products/AnycubicPhotonM3_6.jpg?v=1682831214) | `printer_photon_m3.webp` |
| Anycubic Photon D2 | [Photo source](https://cdn.shopify.com/s/files/1/0245/5519/2380/products/7_c000494c-957f-44e8-912e-de91282f31ab.jpg?v=1735197027) | `printer_photon_d2.webp` |
