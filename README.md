# Styles de carte jour / nuit (OpenFreeMap)

**Page d'accueil de démonstration** : `index.html` (MapLibre GL + les styles ci-dessous).
En ligne : https://alexkiddos.github.io/test/ (si GitHub Pages sert la branche `main`).
Thème jour / nuit automatique (ou forcé dans le menu ☰), fond Standard ou Carto,
bornes de recharge réelles d'OpenStreetMap (Overpass), recherche d'adresse (Photon),
options du trajet et filtres enregistrés dans le navigateur.

Deux styles MapLibre, jour et nuit. Ils utilisent les tuiles, polices et icônes
d'OpenFreeMap (schéma OpenMapTiles), sans clé d'API.

| Fichier | Rôle |
|---|---|
| `index.html` | page d'accueil (carte + feuilles « Options du trajet », « Trouver des bornes », « Filtres ») |
| `styles/day.json` / `styles/night.json` | styles jour / nuit |
| `styles/day-carto.json` / `styles/night-carto.json` | variante : tracé coloré des routes d'[openstreetmap-carto-de](https://github.com/giggls/openstreetmap-carto-de) (autoroutes orange à bande centrale jaune, voies rapides roses à bande blanche, nationales roses, D pêche/jaune, rues blanches, chemins colorés) |
| `styles/shields*.json/png` | sprite des cartouches de routes (rouge A/N, jaune D, vert E) |
| `styles/outils/build_styles.py` | génère les deux styles (palettes dans `PALETTES`) |
| `styles/outils/make_shields.py` | génère le sprite des cartouches |

Les styles chargent les cartouches depuis ce dépôt :
`https://raw.githubusercontent.com/alexkiddos/test/main/styles/shields`

## Régénérer

```bash
cd styles
python3 outils/make_shields.py                        # sprite des cartouches
python3 outils/build_styles.py                        # styles, cartouches chargées depuis GitHub
python3 outils/build_styles.py ./styles/shields       # styles, cartouches en chemin relatif (si hébergés avec l'appli)
```

## Tester dans Maputnik

https://maplibre.org/maputnik/ → **Open** → glisser `styles/day.json`, `styles/night.json`, `styles/day-carto.json` ou `styles/night-carto.json`.

Ou coller dans le champ **Style URL** : `https://raw.githubusercontent.com/alexkiddos/test/main/styles/<fichier>.json`

L'ancienne application qui était dans ce dépôt est conservée dans la branche `ancien-main`.
