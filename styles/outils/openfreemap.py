"""Adapte les styles fusionnés (lawatture-jour/nuit.json) aux tuiles OpenFreeMap, sans clé ni MapTiler :
  - source : https://tiles.openfreemap.org/planet (même schéma OpenMapTiles) ;
  - polices : Noto Sans uniquement (servies par OpenFreeMap, une police par requête) ;
  - icônes : seul le petit sprite Positron / Dark Matter est gardé, hébergé dans le dépôt ;
    les cartouches A6, N346… deviennent du texte sur fond coloré (plus besoin du sprite MapTiler) ;
    les flèches de sens unique (zoom 15+) sont retirées.

Usage : python3 openfreemap.py <dossier_sortie>   (lit lawatture-jour.json / lawatture-nuit.json)
"""
import copy
import json
import os
import sys

OFM_SOURCE = {"type": "vector", "url": "https://tiles.openfreemap.org/planet"}
OFM_GLYPHS = "https://tiles.openfreemap.org/fonts/{fontstack}/{range}.pbf"

# Cartouches : (fond, texte) par classe et par mode
SHIELDS = {
    "jour": {
        "Highway shield":        ("#f2a7b5", "#5a0f26"),
        "Trunk road shield":     ("#fbb79c", "#5c1d0b"),
        "Primary road shield":   ("#fcd6a0", "#4d3200"),
        "Secondary road shield": ("#f3f6a6", "#3b3f00"),
        "Tertiary road shield":  ("#ffffff", "#3a3a3a"),
    },
    "nuit": {
        "Highway shield":        ("#8a2a40", "#ffffff"),
        "Trunk road shield":     ("#8c3b22", "#ffffff"),
        "Primary road shield":   ("#7a5414", "#ffffff"),
        "Secondary road shield": ("#5f6116", "#ffffff"),
        "Tertiary road shield":  ("#3e3e44", "#e6e6e6"),
    },
}
DROP = {"Oneway", "Oneway opposite", "Oneway path"}

# Ligne centrale : jaune au centre des autoroutes, blanche au centre des voies rapides (trunk),
# sur les routes, ponts et tunnels (pas les bretelles), à partir du zoom 8, 30 % de la largeur.
CENTRE = {"Highway": "#ffd400", "Trunk": "#ffffff"}
CENTRE_RATIO = 0.3
CENTRE_MINZOOM = 8


def add_centre_lines(layers):
    out = []
    for l in layers:
        out.append(l)
        lid = l["id"]
        cls = next((c for c in CENTRE if lid.startswith(c)), None)
        if (cls and l["type"] == "line" and "outline" not in lid and "link" not in lid.lower()
                and "construction" not in lid and "shield" not in lid):
            w = l["paint"]["line-width"]
            if isinstance(w, dict) and "stops" in w:
                w = {**w, "stops": [[z, round(v * CENTRE_RATIO, 2)] for z, v in w["stops"]]}
            out.append({**copy.deepcopy(l), "id": lid + " centre", "minzoom": max(l.get("minzoom", 0), CENTRE_MINZOOM),
                        "layout": {**l.get("layout", {}), "line-cap": "butt"},
                        "paint": {"line-color": CENTRE[cls], "line-width": w, "line-opacity": 0.95}})
    return out


def noto(fontstack):
    name = " ".join(fontstack).lower()
    if "italic" in name:
        return ["Noto Sans Italic"]
    if any(w in name for w in ("bold", "semi", "medium")):
        return ["Noto Sans Bold"]
    return ["Noto Sans Regular"]


def fix_fonts(value):
    if isinstance(value, list) and value and all(isinstance(v, str) for v in value):
        return noto(value)
    if isinstance(value, dict) and "stops" in value:
        return {**value, "stops": [[z, fix_fonts(v)] for z, v in value["stops"]]}
    return value


def convert(style, mode, sprite_url):
    st = copy.deepcopy(style)
    st["sources"] = {"openmaptiles": dict(OFM_SOURCE)}
    st["glyphs"] = OFM_GLYPHS
    st["sprite"] = [{"id": "fond", "url": sprite_url}]
    layers = []
    for l in st["layers"]:
        if l["id"] in DROP:
            continue
        lay = l.get("layout", {})
        if "text-font" in lay:
            lay["text-font"] = fix_fonts(lay["text-font"])
        if l["id"] in SHIELDS[mode]:
            bg, fg = SHIELDS[mode][l["id"]]
            for k in [k for k in lay if k.startswith("icon-")]:
                del lay[k]
            lay["text-font"] = ["Noto Sans Bold"]
            lay["text-letter-spacing"] = 0.04
            l["paint"] = {"text-color": fg, "text-halo-color": bg, "text-halo-width": 3, "text-halo-blur": 0}
        layers.append(l)
    st["layers"] = add_centre_lines(layers)
    return st


if __name__ == "__main__":
    out = sys.argv[1]
    os.makedirs(out, exist_ok=True)
    for mode in ("jour", "nuit"):
        src = json.load(open(f"lawatture-{mode}.json", encoding="utf-8"))
        st = convert(src, mode, f"./styles/sprite-{mode}")
        path = os.path.join(out, f"lawatture-{mode}.json")
        json.dump(st, open(path, "w", encoding="utf-8"), ensure_ascii=False, separators=(",", ":"))
        print("écrit", path, len(st["layers"]), "couches", os.path.getsize(path) // 1024, "Ko")
