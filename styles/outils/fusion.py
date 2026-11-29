"""Fusionne deux styles OpenMapTiles :
  - tout le fond de carte (fond, eau, végétation, bâti, voies ferrées, limites, noms de lieux)
    vient de Positron (jour) ou Dark Matter (nuit) ;
  - les routes et leurs cartouches (A6, N346…) viennent du style « OSM OpenMapTiles » de MapTiler.

Usage : python3 fusion.py osm-openmaptiles.json positron.json dark-matter.json
        -> lawatture-jour.json, lawatture-nuit.json

Couleurs des routes : jour = road_day (couleurs pâles assombries), nuit = road_night,
réglables dans grisify.py.
"""
import copy
import json
import re
import sys

import hierarchie
from grisify import is_road, is_shield, map_colors, road_day, road_night

# Couches de routes du fond (Positron / Dark Matter) à retirer : remplacées par celles d'OSM.
BASE_ROAD = re.compile(r"^(highway_(?!name_other|path)|road_(?!area_pier|pier)|tunnel_motorway|bridge_)")
BASE_SPRITE_ID = "fond"


def base_is_road(layer):
    return BASE_ROAD.search(layer["id"]) is not None


def prefix_icons(value, names):
    """Préfixe les noms d'icônes du sprite du fond (circle-11 -> fond:circle-11)."""
    if isinstance(value, str):
        return f"{BASE_SPRITE_ID}:{value}" if value in names else value
    if isinstance(value, list):
        return [prefix_icons(v, names) for v in value]
    if isinstance(value, dict):
        return {k: prefix_icons(v, names) for k, v in value.items()}
    return value


def icon_names(value, out):
    if isinstance(value, str):
        if value and value not in ("zoom",):
            out.add(value)
    elif isinstance(value, list):
        for v in value[1:] if value and isinstance(value[0], str) and value[0] in ("step", "get", "image", "coalesce", "match") else value:
            icon_names(v, out)
    elif isinstance(value, dict):
        for st in value.get("stops", []):
            icon_names(st[1], out)


# ------------------------------------------------------------------
# Mode jour : gris clairs des petites routes en vue large (avant z10.5) foncés pour
# ressortir sur Positron. Épaisseurs et liserés : voir hierarchie.py.
GRAY_DARKEN = 0.78


def _gray_fill(c):
    from grisify import fmt, lum
    r, g, b, a = c
    chroma = (max(r, g, b) - min(r, g, b)) / 255
    v = lum(r, g, b)
    if chroma < 0.08 and 140 < v < 240:          # gris clair : on fonce ; le blanc reste blanc
        return fmt(v * GRAY_DARKEN, v * GRAY_DARKEN, v * GRAY_DARKEN, a)
    return fmt(r, g, b, a)


# Textes du fond (noms de lieux, de rues, d'eau) : contraste renforcé, luminosité graduée selon
# l'importance du lieu, halo franc pour les détacher des routes et du fond.
# Jour : Positron écrit tout en gris bleu pâle (#758191 à #bbb) ; nuit : Dark Matter tout en #656565.
DAY_LABELS = {
    "place_city_large":    "#1f2933",
    "place_city":          "#26313d",
    "place_capital":       "#1f2933",
    "place_town":          "#36414d",
    "place_village":       "#4a5561",
    "place_suburb":        "#5a6470",
    "place_other":         "#5a6470",
    "place_state":         "#56606b",
    "place_country_major": "#3f4954",
    "place_country_minor": "#4a5561",
    "place_country_other": "#56606b",
    "highway_name_other":  "#5c5c5c",
    "water_name":          "#4f6f86",
}
DAY_HALO = "rgba(255, 255, 255, 0.92)"
NIGHT_LABELS = {
    "place_city_large":    "#ffffff",
    "place_city":          "#f4f4f4",
    "place_capital":       "#ffffff",
    "place_town":          "#dedede",
    "place_village":       "#c2c2c2",
    "place_suburb":        "#acacac",
    "place_other":         "#acacac",
    "place_state":         "#a6a6a6",
    "place_country_major": "#cfcfcf",
    "place_country_minor": "#bdbdbd",
    "place_country_other": "#ababab",
    "highway_name_other":  "#bababa",
    "water_name":          "#a3b4c4",
}
NIGHT_HALO = "rgba(0, 0, 0, 0.92)"


def style_labels(layer, mode):
    table, halo = (DAY_LABELS, DAY_HALO) if mode == "jour" else (NIGHT_LABELS, NIGHT_HALO)
    color = table.get(layer["id"])
    if not color:
        return
    p = layer.setdefault("paint", {})
    p["text-color"] = color
    p["text-halo-color"] = halo
    p["text-halo-width"] = 1.6
    p["text-halo-blur"] = 0.3


def merge(osm, base, mode):
    road_fn = road_day if mode == "jour" else road_night

    # 1. couches de routes OSM (avec couleurs ajustées) et cartouches (intacts)
    roads, shields = [], []
    for l in osm["layers"]:
        if is_shield(l):
            shields.append(copy.deepcopy(l))
        elif is_road(l):
            l = copy.deepcopy(l)
            for k, v in list(l.get("paint", {}).items()):
                if k.endswith("color"):
                    l["paint"][k] = map_colors(v, road_fn)
            if mode == "jour" and "outline" not in l["id"] and "line-color" in l.get("paint", {}):
                l["paint"]["line-color"] = map_colors(l["paint"]["line-color"], _gray_fill)
            hierarchie.apply(l, mode)
            roads.append(l)

    # 2. fond : on retire ses routes, on insère celles d'OSM à leur place
    names = set()
    for l in base["layers"]:
        if "icon-image" in l.get("layout", {}):
            icon_names(l["layout"]["icon-image"], names)
    names.discard("")

    layers, roads_done, shields_done = [], False, False
    for l in base["layers"]:
        l = copy.deepcopy(l)
        if "icon-image" in l.get("layout", {}):
            l["layout"]["icon-image"] = prefix_icons(l["layout"]["icon-image"], names)
        if l.get("source-layer") == "transportation" and base_is_road(l):
            if not roads_done:
                layers += roads
                roads_done = True
            continue
        if l.get("source-layer") == "transportation_name" and l["id"] != "highway_name_other":
            continue                                    # numéros d'autoroute du fond : doublon des cartouches
        style_labels(l, mode)
        layers.append(l)
        if l["id"] == "highway_name_other" and not shields_done:
            layers += shields
            shields_done = True
    if not shields_done:
        layers += shields

    ids = [l["id"] for l in layers]
    assert len(ids) == len(set(ids)), "identifiants de couches en double"

    return {
        "version": 8,
        "name": f"LaWatture — {mode}",
        "id": f"lawatture-{mode}",
        "center": [4.85, 45.75], "zoom": 9,
        # Tuiles et polices MapTiler : remplacer la clé de démo par ta clé MapTiler.
        "sources": copy.deepcopy(osm["sources"]),
        "glyphs": osm["glyphs"],
        "sprite": [
            {"id": "default", "url": osm["sprite"]},          # icônes des routes OSM (cartouches, sens unique)
            {"id": BASE_SPRITE_ID, "url": base["sprite"]},    # points des villes Positron / Dark Matter
        ],
        "layers": layers,
    }


if __name__ == "__main__":
    osm = json.load(open(sys.argv[1], encoding="utf-8"))
    for mode, path in (("jour", sys.argv[2]), ("nuit", sys.argv[3])):
        st = merge(osm, json.load(open(path, encoding="utf-8")), mode)
        out = f"lawatture-{mode}.json"
        json.dump(st, open(out, "w", encoding="utf-8"), ensure_ascii=False, indent=2)
        print("écrit", out, "-", len(st["layers"]), "couches")
