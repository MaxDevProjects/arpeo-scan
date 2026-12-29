# Arpéo Scan

Le module qui lit les partitions photographiées pour l'application **Arpéo**. C'est une application Android sans icône ni écran : une autre application lui confie des images, il rend ce qu'il y voit.

- **Partitions** de piano imprimées, en photo ou scannées : rendues en MusicXML.
- **Tablatures** de guitare à six cordes : les cases, les barres, les reprises et les hampes.
- **Texte** : chaque lettre d'une feuille d'accords, à sa place sur la page.

Tout se passe sur le téléphone. Le module ne demande **aucune autorisation** : il n'a pas accès à Internet, ni aux fichiers du téléphone, et ne voit que les images qu'on lui confie.

C'est un logiciel libre, sous licence [AGPL-3.0](LICENSE) avec la [« homr app permission »](LICENSE_EXCEPTION.md). Toute application peut s'en servir : [docs/PROTOCOLE.md](docs/PROTOCOLE.md) décrit les messages à échanger.

## Installer

Arpéo propose elle-même d'installer le module. Il se trouve aussi dans les [versions publiées](https://github.com/MaxDevProjects/arpeo-scan/releases). Il faut Android 8 ou plus et un processeur 64 bits (arm64-v8a). Une fois installé, il n'apparaît que dans la liste des applications des réglages d'Android, d'où il peut être désinstallé.

## Limites

- Conçu pour des partitions imprimées ; le manuscrit n'est pas pris en charge.
- La lecture fait des erreurs, surtout sur une photo floue, sombre ou très chargée.
- D'une partition, les paroles, les doigtés et les titres ne sont pas lus. D'une tablature, les effets (tirés, glissés, vibratos) non plus.

## Comment ça marche

| Dossier | Rôle |
| --- | --- |
| `engine` | Le moteur de lecture, en Kotlin pur : il fonctionne aussi sur un ordinateur, ce qui permet de le tester. |
| `app` | L'application Android : un seul service, qui reçoit les images et rend les résultats. |
| `buildSrc` | L'allègement des réseaux, à la compilation. |
| `tools/tablature` | De quoi entraîner le réseau qui lit les tablatures. |

La lecture des partitions est un portage en Kotlin de [homr](https://github.com/liebharc/homr) :

1. redressement des contrastes et recadrage de la page ;
2. segmentation : un réseau repère portées, têtes de notes, hampes, clés ;
3. reconstruction des portées et regroupement en systèmes ;
4. lecture de chaque système par un transformeur image vers symboles ;
5. écriture du MusicXML : voix, liaisons, triolets, altérations.

Sur 19 pages d'essai (Mozart, Joplin, Schubert, Clara et Robert Schumann, Chopin, Schoenberg, et des fausses photos), la version Kotlin donne exactement les mêmes symboles que la version Python d'origine.

Les tablatures ont leur propre lecteur : les groupes de six lignes sont repérés et redressés, puis un petit réseau (1,8 Mo, dans le dépôt) dit pour chaque corde ce qu'elle porte et ce que valent les hampes. Sur une centaine de tablatures d'essai (gravées, en texte, et en fausses photos), 97 à 100 % des notes imprimées sont lues, et 95 % dans du texte.

Le texte passe par deux réseaux de [PaddleOCR](https://github.com/PaddlePaddle/PaddleOCR) (PP-OCRv6) : l'un repère les lignes, l'autre les déchiffre.

## Compiler

Il faut un JDK 17 ou plus et le SDK Android (`ANDROID_HOME`).

```sh
./gradlew :app:assembleDebug   # APK de développement, installable à côté de la version finale
./gradlew :engine:test
./gradlew :engine:readScore --args="page1.jpg page2.jpg sortie.musicxml"   # lire des images sur l'ordinateur
```

Les réseaux de neurones (environ 205 Mo) ne sont pas dans le dépôt : la première compilation les télécharge depuis les versions publiées de homr et de [RapidOCR](https://github.com/RapidAI/RapidOCR) et vérifie leur empreinte SHA-256. Elle range ensuite leurs poids sur 16 bits au lieu de 32 (`buildSrc/…/HalfPrecision.kt`), ce qui allège l'APK d'un tiers. Sur 42 essais, soit plusieurs milliers de notes, la lecture est aussi bonne : une note de mieux, une de moins.

Les tests emploient OpenCV pour ordinateur, sous Linux x86-64 ; il faut le paquet `libgtk2.0-0` (ou `libgtk2.0-0t64`). Pour un émulateur x86-64, ajouter `-Pemulateur`.

### Signature

La clé n'est jamais dans le dépôt. La compilation finale la lit dans l'environnement :

```sh
export SIGNING_STORE_FILE=/chemin/vers/release.p12
export SIGNING_STORE_PASSWORD=...
export SIGNING_KEY_ALIAS=...
./gradlew :app:assembleRelease
```

Arpéo ne confie ses images qu'à un module signé avec la même clé qu'elle.

## Licences

Uses homr (https://github.com/liebharc/homr), licensed under AGPL-3.0.

**Code : AGPL-3.0 with the homr app permission.** Voir [LICENSE](LICENSE) et [LICENSE_EXCEPTION.md](LICENSE_EXCEPTION.md), copié de homr sans changement. Le moteur est un portage en Kotlin du dossier `homr/` de homr, à partir du commit [`36cd065`](https://github.com/liebharc/homr/tree/36cd065), modifié depuis le 24 décembre 2026 ; chaque fichier porté le dit en tête. Nos ajouts sont distribués sous la même licence et la même permission. Le tout est fourni sans aucune garantie.

homr s'appuie lui-même sur [oemer](https://github.com/BreezeWhite/oemer) (MIT) et [Polyphonic-TrOMR](https://github.com/NetEase/Polyphonic-TrOMR) (Apache-2.0).

**Modèles de lecture des partitions** : homr model weights by the homr contributors, https://github.com/liebharc/homr, licensed under [CC BY-SA 4.0](https://creativecommons.org/licenses/by-sa/4.0/) (voir [LICENSE_WEIGHTS.md](LICENSE_WEIGHTS.md)). Modification : poids rangés sur 16 bits au lieu de 32 ; les modèles modifiés, dans l'APK, restent sous la même licence. Données d'entraînement déclarées par homr : DeepScoresV2 (CC BY 4.0), OpenScore Lieder et StringQuartets (CC0), GrandStaff, PDMX (CC BY 4.0), homr-photo-pages par slobaspeed (CC BY-SA 4.0).

**Modèles de lecture du texte** : PP-OCRv6, par PaddleOCR (Baidu), convertis par [RapidOCR](https://github.com/RapidAI/RapidOCR), Apache-2.0. Modification : poids rangés sur 16 bits.

**Modèle de lecture des tablatures** : le nôtre, entraîné avec `tools/tablature`, sous la même licence que le code.

**Bibliothèques** : [OpenCV](https://opencv.org) (Apache-2.0), [ONNX Runtime](https://onnxruntime.ai) (MIT).

Le texte des licences de ces projets est dans [third_party](third_party).
