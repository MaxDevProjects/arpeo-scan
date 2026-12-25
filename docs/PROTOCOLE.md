# Se servir d'Arpéo Scan depuis une autre application

Le module est un service Android lié (*bound service*). Les échanges passent par des `Messenger` : aucune bibliothèque n'est nécessaire.

## Se relier

Dans le manifeste de l'application :

```xml
<queries>
    <intent>
        <action android:name="com.clowerstudio.arpeoscan.action.READ" />
    </intent>
</queries>
```

Le service est `com.clowerstudio.arpeoscan.ScanService`, dans le paquet `com.clowerstudio.arpeoscan` (`com.clowerstudio.arpeoscan.dev` pour une version de développement). Sa méta-donnée `com.clowerstudio.arpeoscan.protocol` donne la version de ce protocole : **1**.

```kotlin
val intent = Intent("com.clowerstudio.arpeoscan.action.READ")
    .setClassName("com.clowerstudio.arpeoscan", "com.clowerstudio.arpeoscan.ScanService")
bindService(intent, connection, Context.BIND_AUTO_CREATE or Context.BIND_IMPORTANT)
```

Le module travaille tant qu'une application est reliée. Lire une page prend de quelques secondes à une minute : relier le module depuis un service au premier plan évite qu'Android ne l'arrête.

## Demander

Chaque demande est un `Message` : `what` dit ce qu'on veut, `arg1` est un numéro choisi par l'application et repris dans les réponses, `replyTo` est le `Messenger` qui les recevra. Les demandes sont traitées une par une, dans l'ordre.

| `what` | Demande | Images | Écrit un résultat |
| --- | --- | --- | --- |
| 1 | `READ_TEXT` : le texte d'une page | la première | oui, sauf si la page montre une portée |
| 2 | `FIND_STAVES` : la page montre-t-elle une portée ou une tablature ? | la première | non |
| 3 | `READ_MUSIC` : la musique de toutes les pages | toutes | oui |
| 4 | `CANCEL` : arrêter la demande `arg1` | | |

Dans `data` :

- `pages` : liste de `ParcelFileDescriptor` ouverts en lecture, un par image (JPEG, PNG, WebP) ;
- `result` : liste d'un seul `ParcelFileDescriptor` ouvert en écriture sur un fichier vide, où le module écrit son résultat en JSON (UTF-8) ;
- `evenWithStaves` (booléen, pour `READ_TEXT`) : lire le texte même si la page montre une portée.

Des descripteurs de fichiers plutôt que des adresses : le module n'a besoin d'aucun droit sur les fichiers de l'application.

## Recevoir

| `what` | Réponse | `data` |
| --- | --- | --- |
| 10 | `PROGRESS`, pendant `READ_MUSIC` | `page` (à partir de 0), `step` (`SEGMENTATION`, `LAYOUT`, `READING`), `progress` (de 0 à 1 dans l'étape) |
| 11 | `DONE` | `hasStaves` pour `READ_TEXT` et `FIND_STAVES` |
| 12 | `FAILED` | `reason` (`NO_STAFF`, `CANCELLED`, `OUT_OF_MEMORY`, `ERROR`) et `message` |

`READ_TEXT` regarde seulement si une portée bien droite saute aux yeux. Sur une photo de travers, `FIND_STAVES` est bien plus sûr, et prend quelques secondes.

## Les résultats

Les places sont en points de l'image reçue, depuis le coin en haut à gauche.

### Texte

```json
{ "text": "AmHello", "places": [[120.5, 131.0, 88.2, 22.4], …] }
```

Une place par caractère de `text` : bord gauche, bord droit, hauteur de la ligne, taille de la lettre. Les lettres sont redressées si la page penche. Les espaces ne sont pas rendus de façon sûre : se fier aux places.

### Musique

```json
{
  "isTablature": false,
  "musicXml": "<?xml …",
  "pages": [
    { "page": 0, "notes": [[310.2, 415.8, 0, 0], …], "tablature": [], "frets": [] }
  ]
}
```

- `isTablature` : la plupart des pages sont des tablatures. `musicXml` n'est alors que la portée imprimée au-dessus, ou `null` s'il n'y en a pas.
- `pages` : les pages lues ; celles qui n'avaient pas de portée n'y sont pas. `page` est leur rang parmi les images reçues.
- `notes` : x, y, 1 si la note est sur la portée du bas (0 sinon), et le rang de sa mesure dans `musicXml` (-1 si elle n'y est pas).
- `frets`, pour une tablature : x, y, rang de la ligne dans `tablature`, rang de l'accord dans ses `events`.
- `tablature` : les lignes de la page, de haut en bas. Le module dit ce qui est imprimé, sans en déduire le rythme. Les abscisses sont en interlignes depuis le début de la ligne.

```json
{
  "events": [{ "x": 6.1, "up": [0.98, 0, 0, 0.01, 0, 0, 0, 0, 0], "down": […], "notes": [[3, 0, 0], [6, 3, 0]] }],
  "rests": [[12.4, 2, 0]],
  "bars": [[20.0, "SINGLE"]],
  "times": [[4.2, 4, 4]]
}
```

- `notes` : corde (1 pour la plus aiguë), case (-1 pour une corde étouffée), 1 si elle est entre parenthèses.
- `up`, `down` : la hampe au-dessus et en dessous. Sept probabilités (aucune, ronde, blanche, noire, croche, double, triple), puis celle d'un point et celle d'un triolet.
- `rests` : x, type (0 pour une pause, 1 pour une demi-pause, 2 pour un soupir…), 1 s'il est pointé.
- Devant la première barre d'une ligne, ce n'est pas de la musique : le nom d'une corde peut y passer pour une case.
- `bars` : x, puis `SINGLE`, `DOUBLE`, `END`, `REPEAT_START`, `REPEAT_END` ou `REPEAT_BOTH`.
- `times` : x, puis la mesure (temps, valeur du temps).
