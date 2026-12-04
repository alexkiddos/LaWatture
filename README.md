# Styles de carte façon ABRP (OpenFreeMap)

Deux styles MapLibre, jour et nuit, inspirés d'A Better Routeplanner. Ils utilisent les tuiles,
polices et icônes d'OpenFreeMap (schéma OpenMapTiles), sans clé d'API.

| Fichier | Rôle |
|---|---|
| `styles/abrp-day.json` / `styles/abrp-night.json` | styles jour / nuit |
| `styles/abrp-shields*.json/png` | sprite des cartouches de routes (rouge A/N, jaune D, vert E) |
| `styles/outils/abrp_build.py` | génère les deux styles (palettes dans `PALETTES`) |
| `styles/outils/abrp_shields.py` | génère le sprite des cartouches |

Les styles chargent les cartouches depuis ce dépôt :
`https://raw.githubusercontent.com/alexkiddos/test/main/styles/abrp-shields`

## Régénérer

```bash
cd styles
python3 outils/abrp_shields.py                       # sprite des cartouches
python3 outils/abrp_build.py                         # styles, cartouches chargées depuis GitHub
python3 outils/abrp_build.py ./styles/abrp-shields   # styles, cartouches en chemin relatif (si hébergés avec l'appli)
```

## Tester dans Maputnik

https://maplibre.org/maputnik/ → **Open** → glisser `styles/abrp-day.json` ou `styles/abrp-night.json`.

L'ancienne application qui était dans ce dépôt est conservée dans la branche `ancien-main`.
