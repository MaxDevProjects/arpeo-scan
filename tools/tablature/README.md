# Entraîner le lecteur de tablatures

Le réseau qui lit les tablatures (`engine/src/main/resources/tablature.onnx`) n'a jamais vu de vraies tablatures : il est entraîné sur des images de synthèse, dont on connaît les réponses. Tout tourne sur un ordinateur ordinaire, sans carte graphique, en moins de deux heures.

1. Installer Python 3.10 ou plus, puis `pip install torch onnx numpy opencv-python-headless pillow`. `fontconfig` et un bon choix de polices (`fonts-*` sous Debian) donnent des chiffres variés.
2. Mettre dans `fonts/` deux polices de musique libres : [Bravura.otf](https://github.com/steinbergmedia/bravura) et `emmentaler-20.otf`, livrée avec [LilyPond](https://lilypond.org).
3. `python generate.py exemples 22000` dessine les exemples : tablatures gravées ou en texte, avec ou sans hampes, sous une portée ou seules, puis abîmées comme par une photo.
4. `python train.py exemples reseau.pt` entraîne le réseau.
5. `python export.py reseau.pt ../../engine/src/main/resources/tablature.onnx`, puis `./gradlew :engine:test`.

`python generate.py --look 500` montre quelques exemples et leurs réponses dans `look.png`.
