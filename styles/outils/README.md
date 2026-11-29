# Génération des styles de carte

Les fichiers `../lawatture-jour.json` et `../lawatture-nuit.json` sont générés par ces scripts
à partir de trois styles OpenMapTiles :

- **OSM OpenMapTiles** (style « OpenStreetMap » de MapTiler, exporté depuis Maputnik) : couches de routes ;
- **Positron** et **Dark Matter** (https://github.com/openmaptiles) : tout le reste (fond, eau, bâti, noms…).

```bash
python3 fusion.py osm-openmaptiles.json positron/style.json dark-matter/style.json   # -> lawatture-jour/nuit.json (tuiles MapTiler)
python3 openfreemap.py ..                                                           # -> version OpenFreeMap dans styles/
```

- `grisify.py` : couleurs des routes jour / nuit (`DAY_STRENGTH`, `DAY_L_MIN`, `road_night`)
- `hierarchie.py` : épaisseurs (`FILL`), liserés (`MARGIN`, `CASING_DAY`) par classe de route
- `fusion.py` : assemblage fond + routes, noms de lieux de nuit (`NIGHT_LABELS`)
- `openfreemap.py` : source OpenFreeMap, polices Noto Sans, cartouches de numéros en texte

Les sprites `sprite-jour*` / `sprite-nuit*` sont ceux de Positron / Dark Matter (branche `gh-pages`).
