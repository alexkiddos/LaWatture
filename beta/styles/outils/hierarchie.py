"""Hiérarchie visuelle des routes (couches du style OSM OpenMapTiles).

Chaque classe reçoit, à tous les zooms :
  - une épaisseur de remplissage strictement décroissante
    autoroute > nationale > principale > secondaire > tertiaire > rue > service ;
  - un liseré dont l'épaisseur ET la force (couleur foncée) décroissent dans le même ordre (mode jour).
Les bretelles prennent une fraction de leur classe. Ponts, tunnels et routes en travaux
suivent la même échelle.
"""
import re

# Épaisseurs de remplissage (px) par zoom. Une seule échelle pour toute la carte.
FILL = {
    "motorway":  [(5, 0.9), (7, 1.8), (9, 2.9), (11, 4.2), (13, 6.6), (15, 11), (17, 19), (18, 25)],
    "trunk":     [(5, 0.7), (7, 1.5), (9, 2.4), (11, 3.5), (13, 5.6), (15, 9.5), (17, 16.5), (18, 22)],
    "primary":   [(7, 1.1), (9, 1.9), (11, 2.9), (13, 4.7), (15, 8.2), (17, 14.5), (18, 19)],
    "secondary": [(8, 0.8), (9, 1.3), (11, 2.3), (13, 3.9), (15, 7), (17, 12.5), (18, 16.5)],
    "tertiary":  [(9, 0.6), (11, 1.7), (13, 3.2), (15, 5.9), (17, 10.5), (18, 14)],
    "minor":     [(12, 0.8), (13, 2.2), (15, 4.6), (17, 8.5), (18, 11.5)],
    "service":   [(13, 0.6), (15, 2.0), (17, 4.6), (18, 6.5)],
}
# Liseré = remplissage + 2 × marge (px de chaque côté), marge réduite en vue large.
MARGIN = {"motorway": 1.0, "trunk": 0.9, "primary": 0.8, "secondary": 0.7,
          "tertiary": 0.6, "minor": 0.55, "service": 0.5}
LINK_RATIO = {"motorway": 0.55, "default": 0.65}

# Couleur des liserés en mode jour : du plus fort au plus discret.
CASING_DAY = {
    "motorway":  "#9e1f45",
    "trunk":     "#a8402a",
    "primary":   "#9a6a1c",
    "secondary": "#8a8f2a",
    "tertiary":  "#8c8c8c",
    "minor":     "#a3a3a3",
    "service":   "#b5b5b5",
}
# Zoom d'apparition des liserés (avant : trait simple).
CASING_MINZOOM = {"motorway": 5, "trunk": 7, "primary": 7, "secondary": 10,
                  "tertiary": 11, "minor": 13, "service": 14}

CLASS_RE = re.compile(r"^(Highway|Trunk|Primary|Secondary|Tertiary|Minor|Street|Service|Link)\b")
CLASS_MAP = {"Highway": "motorway", "Trunk": "trunk", "Primary": "primary", "Secondary": "secondary",
             "Tertiary": "tertiary", "Minor": "minor", "Street": "minor", "Service": "service",
             "Link": "primary"}


def classify(layer_id):
    m = CLASS_RE.match(layer_id)
    if not m:
        return None
    cls = CLASS_MAP[m.group(1)]
    low = layer_id.lower()
    return {
        "cls": cls,
        "link": "link" in low,
        "casing": "outline" in low,
        "construction": "construction" in low,
        "dash": low.endswith("dash"),
    }


def _stops(cls, link, casing, factor=1.0):
    ratio = (LINK_RATIO.get(cls, LINK_RATIO["default"]) if link else 1.0) * factor
    out = []
    for z, w in FILL[cls]:
        v = w * ratio
        if casing:
            v += 2 * MARGIN[cls] * (0.6 if z < 10 else 1.0)
        out.append([z, round(v, 2)])
    return {"base": 1.2, "stops": out}


def apply(layer, mode):
    """Modifie la couche en place. Renvoie True si elle a été traitée."""
    if layer.get("type") != "line":
        return False
    info = classify(layer["id"])
    if not info:
        return False
    cls = info["cls"]
    p = layer.setdefault("paint", {})
    factor = 0.6 if info["dash"] else 1.0
    p["line-width"] = _stops(cls, info["link"], info["casing"], factor)

    if info["casing"]:
        if mode == "jour":
            p["line-color"] = CASING_DAY[cls]
            p["line-opacity"] = 1
        mz = CASING_MINZOOM[cls] + (1 if info["link"] else 0)
        layer["minzoom"] = max(mz, layer.get("minzoom", 0)) if info["link"] else mz
    return True
