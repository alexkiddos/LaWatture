"""Passe un style MapLibre OpenMapTiles (ex. « OSM OpenMapTiles » / OpenStreetMap de MapTiler) en nuances de gris,
SAUF les routes, qui gardent leurs couleurs d'origine.

Usage : python3 grisify.py style.json  -> écrit lawatture-osm-jour.json et lawatture-osm-nuit.json

- Jour : tout ce qui n'est pas une route est converti en gris de même luminance.
- Nuit : le gris est inversé (fond clair -> fond sombre, texte sombre -> texte clair) ;
         les routes gardent leur teinte mais sont assombries, et les routes blanches/grises
         (petites rues) passent en gris sombre pour ne pas éblouir.
"""
import colorsys
import copy
import json
import re
import sys

# Couches considérées comme "routes" : calque transportation hors rail, téléphériques, ferries, chemins.
NON_ROAD = re.compile(r"rail|subway|path|pier|platform|pedestrian|bridge area|cablecar|aerial|ferry|footway|cycleway|bridleway|steps|transit", re.I)


def is_shield(layer):
    """Cartouches de numéros (A6, N346…) : image colorée du sprite + texte foncé.
    On les laisse intacts dans les deux modes, sinon le texte devient illisible
    sur le fond clair de l'image."""
    return layer.get("source-layer") == "transportation_name" and "icon-image" in layer.get("layout", {})


def is_road(layer):
    return layer.get("source-layer") == "transportation" and not NON_ROAD.search(layer["id"])


# ------------------------------------------------------------ couleurs
def parse(s):
    """Retourne (r, g, b, a) en 0-255 / 0-1, ou None si ce n'est pas une couleur."""
    s = s.strip().lower()
    m = re.fullmatch(r"#([0-9a-f]{3}|[0-9a-f]{6})", s)
    if m:
        h = m.group(1)
        if len(h) == 3:
            h = "".join(c * 2 for c in h)
        return int(h[0:2], 16), int(h[2:4], 16), int(h[4:6], 16), 1.0
    m = re.fullmatch(r"rgba?\(([^)]*)\)", s)
    if m:
        p = [float(x) for x in m.group(1).split(",")]
        return p[0], p[1], p[2], p[3] if len(p) > 3 else 1.0
    m = re.fullmatch(r"hsla?\(([^)]*)\)", s)
    if m:
        p = [x.strip().rstrip("%") for x in m.group(1).split(",")]
        h, sat, l = float(p[0]) / 360, float(p[1]) / 100, float(p[2]) / 100
        r, g, b = colorsys.hls_to_rgb(h, l, sat)
        return r * 255, g * 255, b * 255, float(p[3]) if len(p) > 3 else 1.0
    return None


def fmt(r, g, b, a):
    r, g, b = (max(0, min(255, round(v))) for v in (r, g, b))
    if a >= 0.999:
        return f"#{r:02x}{g:02x}{b:02x}"
    return f"rgba({r}, {g}, {b}, {round(a, 3)})"


def lum(r, g, b):
    return 0.2126 * r + 0.7152 * g + 0.0722 * b


def night_gray(v):
    # fond clair (~248) -> ~20 ; texte sombre (~50) -> ~200
    return 14 + (255 - v) * 0.9


def gray_day(c):
    r, g, b, a = c
    v = lum(r, g, b)
    return fmt(v, v, v, a)


def gray_night(c):
    r, g, b, a = c
    v = night_gray(lum(r, g, b))
    return fmt(v, v, v, a)


# Mode jour : les couleurs de route claires et colorées (jaune, orange, saumon, rose)
# sont assombries pour ressortir sur le fond gris clair. 1 = pas de changement, 0 = tout à L_MIN.
DAY_L_MIN = 0.60       # luminosité plancher des couleurs concernées
DAY_STRENGTH = 0.35    # part de l'écart au-dessus du plancher que l'on conserve


def road_day(c):
    r, g, b, a = c
    chroma = (max(r, g, b) - min(r, g, b)) / 255
    h, l, s = colorsys.rgb_to_hls(r / 255, g / 255, b / 255)
    if chroma < 0.08 or l <= DAY_L_MIN:    # blanc / gris / liserés foncés : inchangés
        return fmt(r, g, b, a)
    l = DAY_L_MIN + (l - DAY_L_MIN) * DAY_STRENGTH
    r2, g2, b2 = colorsys.hls_to_rgb(h, l, min(1, s * 1.1))
    return fmt(r2 * 255, g2 * 255, b2 * 255, a)


def road_night(c):
    r, g, b, a = c
    chroma = (max(r, g, b) - min(r, g, b)) / 255
    if chroma < 0.08:                      # blanc / gris : petites rues
        v = 30 + (lum(r, g, b) / 255) * 60  # -> gris sombre 30..90
        return fmt(v, v, v, a)
    h, l, s = colorsys.rgb_to_hls(r / 255, g / 255, b / 255)
    l = 0.22 + max(0, l - 0.22) * 0.45     # assombrit en gardant l'ordre fill > casing
    r2, g2, b2 = colorsys.hls_to_rgb(h, l, min(1, s * 0.9))
    return fmt(r2 * 255, g2 * 255, b2 * 255, a)


def map_colors(value, fn):
    if isinstance(value, str):
        c = parse(value)
        return fn(c) if c else value
    if isinstance(value, list):
        return [map_colors(v, fn) for v in value]
    if isinstance(value, dict):
        return {k: map_colors(v, fn) for k, v in value.items()}
    return value


def transform(style, mode):
    st = copy.deepcopy(style)
    for layer in st["layers"]:
        if is_shield(layer):
            continue
        road = is_road(layer)
        if road:
            fn = road_day if mode == "jour" else road_night
        else:
            fn = gray_day if mode == "jour" else gray_night
        for k, v in list(layer.get("paint", {}).items()):
            if k.endswith("color"):
                layer["paint"][k] = map_colors(v, fn)
        # icônes de POI : le sprite est en couleur, on les estompe (pas de désaturation possible)
        if (not road and layer.get("type") == "symbol" and "icon-image" in layer.get("layout", {})
                and layer.get("source-layer") != "transportation_name"):
            layer.setdefault("paint", {})["icon-opacity"] = 0.55
    st["name"] = f"LaWatture OSM — {mode}"
    st["id"] = f"lawatture-osm-{mode}"
    # Sources, sprite et polices MapTiler conservés : remplacer la clé de démo
    # "get_your_own_..." par ta propre clé MapTiler pour l'utiliser dans l'app.
    st["center"], st["zoom"] = [4.85, 45.75], 9
    return st


if __name__ == "__main__":
    src = json.load(open(sys.argv[1], encoding="utf-8"))
    for mode in ("jour", "nuit"):
        out = f"lawatture-osm-{mode}.json"
        json.dump(transform(src, mode), open(out, "w", encoding="utf-8"), ensure_ascii=False, indent=2)
        print("écrit", out)
