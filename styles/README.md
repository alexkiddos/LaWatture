# Styles de carte façon ABRP (OpenFreeMap)

Deux styles MapLibre, jour et nuit, inspirés d'A Better Routeplanner. Ils utilisent les tuiles,
polices et icônes d'OpenFreeMap (schéma OpenMapTiles), sans clé d'API.

| Fichier | Rôle |
|---|---|
| `abrp-day.json` / `abrp-night.json` | styles jour / nuit |
| `abrp-shields*.json/png` | sprite des cartouches de routes (rouge A/N, jaune D, vert E) |
| `outils/abrp_build.py` | génère les deux styles (palettes dans `PALETTES`) |
| `outils/abrp_shields.py` | génère le sprite des cartouches |

## Régénérer

```bash
cd styles
python3 outils/abrp_shields.py                  # sprite des cartouches
python3 outils/abrp_build.py                     # styles, cartouches chargées depuis GitHub (pour Maputnik)
python3 outils/abrp_build.py ./styles/abrp-shields   # styles, cartouches en chemin relatif (pour l'appli)
```

## Tester dans Maputnik

https://maplibre.org/maputnik/ → **Open** → glisser `abrp-day.json` ou `abrp-night.json`.
