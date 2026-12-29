# Les réseaux de neurones d'Arpéo Scan

Ce que l'application télécharge à la première lecture d'une image. `./gradlew shrinkModels` refait ces fichiers à partir des originaux.

**Partitions** (`segmentation`, `encoder`, `decoder`, `staff_relations`, `staff_pieces`, `numbers`) : homr model weights by the homr contributors, https://github.com/liebharc/homr, licensed under [CC BY-SA 4.0](https://creativecommons.org/licenses/by-sa/4.0/) (voir [LICENSE_WEIGHTS.md](../LICENSE_WEIGHTS.md)). Modification : poids rangés sur 16 bits au lieu de 32. Les fichiers modifiés restent sous la même licence.

**Texte** (`text_lines`, `text`) : PP-OCRv6, par PaddleOCR (Baidu), convertis au format ONNX par RapidOCR, sous licence Apache-2.0 (voir [third_party](../third_party)). Modification : poids rangés sur 16 bits.

Fournis sans aucune garantie.
