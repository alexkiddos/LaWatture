#!/usr/bin/env python3
"""Construit trafic.json (événements routiers en cours) à partir des flux DATEX II ouverts de Bison Futé.

Source : « Évènements routiers - Réseau routier non concédé » (Directions interdépartementales des routes),
point d'accès national transport.data.gouv.fr / data.gouv.fr, Licence Ouverte 2.0.
https://www.data.gouv.fr/datasets/62558686864eeafd3af07eac

Chaque dossier publié par Bison Futé contient :
  content.xml   état complet (toutes les situations en cours), régénéré périodiquement
  NNNNNN.xml    mises à jour publiées depuis (une ou quelques situations, « allElementUpdate »)
On part de content.xml, puis on rejoue dans l'ordre les mises à jour plus récentes (une situation
remplace la précédente de même id ; fin de vie ou annulation = retirée).

Fichier produit dans --out :
  trafic_routes.json  tracés déjà demandés à GraphHopper (cache entre deux passages)
  trafic_cache.json.gz  dernier content.xml et mises à jour déjà lues de chaque source (cache entre deux passages)
  trafic.json  { t: date de génération, src: [{ id, pub }], n, f: FeatureCollection }
               Une entité par situation (enregistrement le plus important ; les autres résumés dans x) : Point, ou
               LineString de « from » à « to », suivant la route grâce au GraphHopper de LaWatture quand c'est possible.
               Propriétés : k (catégorie), ty (type DATEX), x (types des autres enregistrements), r (route),
               d (description du gestionnaire, non modifiée), dir (1 : ligne orientée dans le sens de circulation
               concerné, chaussées séparées),
               l (localisation en clair), deb / fin (validité), maj (dernière version), q (longueur de bouchon, m),
               v (vitesse limite temporaire), sev (gravité), src (service producteur).

Licence Ouverte : la description est reprise telle quelle ; l'appli affiche la source et l'heure de mise à jour.

Usage :
  python3 outils/trafic_build.py --out out
  python3 outils/trafic_build.py --out out --file content.xml [--file 123.xml …]   # fichiers locaux (tests)

Uniquement la bibliothèque standard (pas de pip dans le workflow).
"""
import argparse
import json
import os
import re
import sys
import urllib.error
import urllib.request
import xml.etree.ElementTree as ET
from datetime import datetime, timedelta, timezone

BASE = "https://tipi.bison-fute.gouv.fr/bison-fute-ouvert/publicationsDIR/Evenementiel-DIR/grt/"
# RRN : routes nationales et autoroutes non concédées (toutes les DIR) ; DIRIF : Île-de-France ; CD22 : Côtes-d'Armor
SOURCES = ["RRN", "DIRIF", "CD22"]
UA = {"User-Agent": "alexkiddos-lawatture-trafic/1.0 (+https://github.com/alexkiddos/LaWatture)"}
NOW = datetime.now(timezone.utc)
XSI = "{http://www.w3.org/2001/XMLSchema-instance}type"

# type DATEX de l'enregistrement -> catégorie affichée
CAT = {
    "AbnormalTraffic": "bouchon",
    "Accident": "accident",
    "ConstructionWorks": "travaux",
    "MaintenanceWorks": "travaux",
    "GeneralObstruction": "obstacle",
    "VehicleObstruction": "obstacle",
    "AnimalPresenceObstruction": "obstacle",
    "EnvironmentalObstruction": "obstacle",
    "InfrastructureDamageObstruction": "obstacle",
    "WeatherRelatedRoadConditions": "meteo",
    "NonWeatherRelatedRoadConditions": "meteo",
    "PoorEnvironmentConditions": "meteo",
}
CLOSED = {"roadClosed", "carriagewayClosures", "closedPermanentlyForTheWinter", "roadBlocked"}


def log(*a):
    print(*a, file=sys.stderr, flush=True)


def get(url, timeout=60):
    with urllib.request.urlopen(urllib.request.Request(url, headers=UA), timeout=timeout) as r:
        return r.read()


def local(tag):
    return tag.rsplit("}", 1)[-1]


def kids(el, name):
    return [c for c in el.iter() if local(c.tag) == name]


def first(el, name):
    for c in el.iter():
        if local(c.tag) == name:
            return c
    return None


def text(el, name):
    c = first(el, name)
    return c.text.strip() if c is not None and c.text else None


def when(s):
    try:
        return datetime.fromisoformat(s.replace("Z", "+00:00")) if s else None
    except ValueError:
        return None


def road(s):
    """N0020 -> N20, A0006B -> A6B (numérotation DATEX à 4 chiffres)."""
    m = re.match(r"^([A-Z]+)0*(\d+)(.*)$", s or "")
    return f"{m.group(1)}{m.group(2)}{m.group(3)}" if m else s


# ------------------------------------------------------------------ lecture ---

def parse(xml):
    """(heure de publication, {id: élément situation})"""
    root = ET.fromstring(xml)
    pub = when(text(root, "publicationTime"))
    sits = {s.get("id"): s for s in root.iter() if local(s.tag) == "situation" and s.get("id")}
    return pub, sits


def listing(src):
    """Mises à jour du dossier : {numéro: heure de dépôt (UTC)} d'après la page d'index."""
    from zoneinfo import ZoneInfo
    html = get(BASE + src + "/").decode("utf-8", "replace")
    out = {}
    for n, t in re.findall(r'href="(\d+)\.xml".*?(\d{4}-\d\d-\d\d \d\d:\d\d)', html):
        out[int(n)] = datetime.strptime(t, "%Y-%m-%d %H:%M").replace(tzinfo=ZoneInfo("Europe/Paris")).astimezone(timezone.utc)
    return out


def ended(sit):
    for r in kids(sit, "situationRecord"):
        lm = first(r, "lifeCycleManagement")
        if lm is not None and any((text(lm, k) or "").lower() == "true" for k in ("end", "cancel")):
            return True
    return False


# Le serveur de Bison Futé est partagé : on l'interroge avec retenue. content.xml n'est retéléchargé que s'il a changé
# (If-Modified-Since), et seules les mises à jour pas encore vues sont demandées (au plus MAX_DELTAS par passage,
# une pause entre deux). Ce qui a déjà été lu est gardé d'un passage à l'autre dans trafic_cache.json.gz.
# Un refus (403, 429…) arrête les demandes à cette source pour ce passage.
MAX_DELTAS = 25
PAUSE = 0.5


def get_cond(url, since=None):
    h = dict(UA)
    if since:
        h["If-Modified-Since"] = since
    try:
        with urllib.request.urlopen(urllib.request.Request(url, headers=h), timeout=120) as r:
            return r.read(), r.headers.get("Last-Modified")
    except urllib.error.HTTPError as e:
        if e.code == 304:
            return None, since
        raise


def load_source(src, st):
    import time
    s = st.setdefault(src, {})
    body, lm = get_cond(BASE + src + "/content.xml", s.get("lm") if s.get("content") else None)
    if body is not None:
        s["content"], s["lm"] = body.decode("utf-8", "replace"), lm
    pub, sits = parse(s["content"].encode("utf-8"))
    seen = s.setdefault("deltas", {})          # numéro (texte) -> XML de la mise à jour
    time.sleep(PAUSE)
    files = listing(src)
    since = (pub or NOW) - timedelta(minutes=2)
    todo = sorted(n for n, t in files.items() if t >= since and str(n) not in seen)[-MAX_DELTAS:]
    for n in todo:
        time.sleep(PAUSE)
        seen[str(n)] = get(f"{BASE}{src}/{n}.xml", timeout=30).decode("utf-8", "replace")
    replayed, newest = 0, pub
    for n in sorted(seen, key=int):
        try:
            p, ss = parse(seen[n].encode("utf-8"))
        except ET.ParseError:
            del seen[n]
            continue
        if pub and p and p <= pub:              # déjà compris dans content.xml : oublié
            del seen[n]
            continue
        for sid, el in ss.items():
            sits[sid] = el
            replayed += 1
        if p and (not newest or p > newest):
            newest = p
    for sid in [k for k, el in sits.items() if ended(el)]:
        del sits[sid]
    log(f"{src} : {len(sits)} situations, {len(todo)} mises à jour demandées, {replayed} rejouées, "
        f"content.xml {'inchangé' if body is None else 'relu'}, publication {newest}")
    return newest, sits


# ---------------------------------------------------------------- conversion ---

def coords(pc):
    try:
        lat, lon = float(text(pc, "latitude")), float(text(pc, "longitude"))
    except (TypeError, ValueError):
        return None
    if not (41 <= lat <= 51.5 and -5.5 <= lon <= 10):     # hors métropole : donnée suspecte
        return None
    return [round(lon, 6), round(lat, 6)]


def geometry(rec):
    loc = first(rec, "groupOfLocations")
    if loc is None:
        return None
    lin = first(loc, "tpegLinearLocation")
    if lin is not None:
        a = first(lin, "from")
        b = first(lin, "to")
        pa = coords(first(a, "pointCoordinates")) if a is not None and first(a, "pointCoordinates") is not None else None
        pb = coords(first(b, "pointCoordinates")) if b is not None and first(b, "pointCoordinates") is not None else None
        if pa and pb and pa != pb:
            return {"type": "LineString", "coordinates": [pa, pb]}
        if pa or pb:
            return {"type": "Point", "coordinates": pa or pb}
    pc = first(loc, "pointCoordinates")
    p = coords(pc) if pc is not None else None
    return {"type": "Point", "coordinates": p} if p else None


def comments(rec, kind):
    # generalPublicComment/comment/values/value, avec generalPublicComment/commentType à côté
    out = []
    for g in kids(rec, "generalPublicComment"):
        if (text(g, "commentType") or "") != kind:
            continue
        v = text(g, "value")
        if v and v not in out:
            out.append(v)
    return out


def category(ty, rec):
    if ty == "RoadOrCarriagewayOrLaneManagement":
        sub = text(rec, "roadOrCarriagewayOrLaneManagementType") or ""
        return "fermeture" if sub in CLOSED else "restriction"
    return CAT.get(ty, "restriction")


RANK = {"accident": 6, "fermeture": 5, "bouchon": 4, "obstacle": 3, "meteo": 2, "travaux": 1, "restriction": 0}


def record(rec):
    """Un enregistrement en cours -> dict, ou None (suspendu, pas commencé, échu, sans position)."""
    if (text(rec, "validityStatus") or "") == "suspended":
        return None
    deb = when(text(rec, "overallStartTime"))
    fin = when(text(rec, "overallEndTime"))
    if deb and deb > NOW + timedelta(minutes=5):    # prévu, pas encore commencé
        return None
    if fin and fin < NOW:
        return None
    geom = geometry(rec)
    if not geom:
        return None
    ty = (rec.get(XSI) or "").split(":")[-1]
    sub = next((c.text for c in rec if local(c.tag).endswith("Type") and c.text and local(c.tag) != "probabilityOfOccurrence"), None)
    q, v = text(rec, "queueLength"), text(rec, "temporarySpeedLimit")
    return {"k": category(ty, rec), "ty": f"{ty}/{sub}" if sub else ty, "geom": geom,
            "r": road(text(rec, "roadNumber")), "d": comments(rec, "description"), "l": comments(rec, "locationDescriptor"),
            "deb": deb, "fin": fin, "maj": text(rec, "situationRecordVersionTime"),
            "src": text(rec, "sourceIdentification"), "q": int(float(q)) if q else None, "v": int(float(v)) if v else None}


def features(sits, src):
    """Une entité par situation : catégorie et position de son enregistrement le plus important, les autres
    enregistrements (limitation de vitesse, interdiction de doubler, voies fermées…) résumés dans « x »."""
    out = []
    for sid, sit in sits.items():
        items = [r for r in (record(x) for x in kids(sit, "situationRecord")) if r]
        if not items:
            continue
        items.sort(key=lambda r: -RANK.get(r["k"], 0))
        main = items[0]
        geom = main["geom"]
        if geom["type"] == "Point":     # une section décrite par un autre enregistrement donne un meilleur tracé
            geom = next((r["geom"] for r in items if r["geom"]["type"] == "LineString"), geom)
        uniq = lambda xs: list(dict.fromkeys(x for x in xs if x))
        debs = [r["deb"] for r in items if r["deb"]]
        fins = [r["fin"] for r in items]
        p = {
            "id": sid,
            "k": main["k"],
            "ty": main["ty"],
            "x": uniq(r["ty"] for r in items[1:] if r["ty"] != main["ty"]),
            "r": next((r["r"] for r in items if r["r"]), None),
            "d": "\n".join(uniq(d for r in items for d in r["d"])),
            "l": " · ".join(uniq(main["l"])[:2]),
            "deb": min(debs).isoformat() if debs else None,
            "fin": max(fins).isoformat() if fins and all(fins) else None,
            "maj": max((r["maj"] for r in items if r["maj"]), default=None),
            "sev": text(sit, "overallSeverity"),
            "src": main["src"] or src,
            "q": max((r["q"] for r in items if r["q"]), default=None),
            "v": min((r["v"] for r in items if r["v"]), default=None),
        }
        out.append({"type": "Feature", "geometry": geom, "properties": {k: x for k, x in p.items() if x not in (None, "", [])}})
    return out


# ------------------------------------------------------------ tracé routier ---
# Une section DATEX n'a que ses deux extrémités. On demande le chemin au GraphHopper de LaWatture pour suivre la
# route, dans les deux sens. Sur une route à chaussées séparées, une extrémité est souvent sur la chaussée d'en face :
# le chemin part dans le mauvais sens, fait demi-tour à l'échangeur suivant et revient (7 km pour une section de 4).
# On le coupe donc entre son dernier passage près du début et son premier passage près de la fin (TRIM_M), ce qui
# retire ces boucles. Le plus court des deux sens est gardé s'il reste proche du vol d'oiseau ; sinon la section
# devient un simple point (milieu), plutôt qu'un segment droit qui couperait à travers champs.
# Résultats gardés d'un passage à l'autre dans trafic_routes.json (seules les sections encore présentes y restent).
GH = "https://api.lawatture.fr/route"
MAX_NEW_ROUTES = 120
TRIM_M = 90
CACHE_V = "v3"          # changer pour recalculer tous les tracés


def crow(a, b):
    import math
    k = math.cos(math.radians((a[1] + b[1]) / 2))
    return math.hypot((a[0] - b[0]) * k, a[1] - b[1]) * 111_195


def length(c):
    return sum(crow(c[i - 1], c[i]) for i in range(1, len(c)))


def gh_path(a, b):
    body = json.dumps({"points": [a, b], "profile": "car", "points_encoded": False, "instructions": False,
                       "elevation": False}).encode()
    req = urllib.request.Request(GH, data=body, headers={**UA, "Content-Type": "application/json"})
    with urllib.request.urlopen(req, timeout=20) as r:
        p = json.load(r)["paths"][0]
    return [[round(x, 5), round(y, 5)] for x, y in p["points"]["coordinates"]]


def trim(c, a, b):
    """Entre le dernier passage près de a et le premier passage près de b (retire demi-tours et boucles)."""
    end = next((i for i, p in enumerate(c) if crow(p, b) < TRIM_M), len(c) - 1)
    start = max((i for i in range(end + 1) if crow(c[i], a) < TRIM_M), default=0)
    return c[start:end + 1]


def road_line(a, b):
    """Tracé le long de la route, ou None. Renvoie (points, sens) : points dans le sens où la circulation peut aller ;
    sens = 1 si l'autre sens est nettement plus long (chaussées séparées : la section ne concerne qu'un sens de
    circulation, l'appli peut l'ignorer quand on roule en face), 0 sinon (route à double sens : sens inconnu)."""
    d0, res = crow(a, b), []
    for x, y in ((a, b), (b, a)):
        try:
            c = trim(gh_path(x, y), x, y)
        except Exception as e:
            log(f"  tracé {x}->{y} : {e}")
            continue
        if len(c) >= 2:
            res.append((length(c), c))
    if not res:
        return None
    res.sort(key=lambda r: r[0])
    d, c = res[0]
    if d > 1.4 * d0 + 300:
        return None
    one_way = len(res) == 1 or res[1][0] > 1.3 * d + 200
    return [c, 1 if one_way else 0]


def snap(feats, out_dir):
    path = os.path.join(out_dir, "trafic_routes.json")
    try:
        with open(path, encoding="utf-8") as fh:
            cache = json.load(fh)
    except (OSError, ValueError):
        cache = {}
    keep, new, ok, pts = {}, 0, 0, 0
    for f in feats:
        g = f["geometry"]
        if g["type"] != "LineString" or len(g["coordinates"]) != 2:
            continue
        a, b = g["coordinates"]
        key = f"{CACHE_V}:{a[0]},{a[1]},{b[0]},{b[1]}"
        if key not in cache and new < MAX_NEW_ROUTES:
            new += 1
            cache[key] = road_line(a, b)
        if key not in cache:
            continue                    # pas encore demandé (limite par passage) : segment droit cette fois-ci
        keep[key] = cache[key]
        if cache[key]:
            g["coordinates"], f["properties"]["dir"] = cache[key]
            if not f["properties"]["dir"]:
                del f["properties"]["dir"]
            ok += 1
        else:                           # pas de tracé fiable : un point au milieu, longueur gardée dans « q »
            f["geometry"] = {"type": "Point", "coordinates": [round((a[0] + b[0]) / 2, 6), round((a[1] + b[1]) / 2, 6)]}
            pts += 1
    with open(path, "w", encoding="utf-8") as fh:
        json.dump(keep, fh, separators=(",", ":"))
    log(f"tracés : {ok} sections le long de la route, {pts} ramenées à un point, {new} nouvelles demandes")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", required=True)
    ap.add_argument("--file", action="append", help="fichier(s) DATEX local(aux), dans l'ordre (tests)")
    ap.add_argument("--no-snap", action="store_true", help="segments droits, sans demander les tracés à GraphHopper")
    a = ap.parse_args()
    os.makedirs(a.out, exist_ok=True)

    feats, src_info = [], []
    if a.file:
        sits, pub = {}, None
        for f in a.file:
            with open(f, "rb") as fh:
                p, s = parse(fh.read())
            sits.update(s)
            pub = p or pub
        for sid in [k for k, el in sits.items() if ended(el)]:
            del sits[sid]
        feats = features(sits, "local")
        src_info.append({"id": "local", "pub": pub.isoformat() if pub else None})
    else:
        import gzip
        cpath = os.path.join(a.out, "trafic_cache.json.gz")
        try:
            with gzip.open(cpath, "rt", encoding="utf-8") as fh:
                state = json.load(fh)
        except (OSError, ValueError):
            state = {}
        seen = set()
        for src in SOURCES:
            try:
                pub, sits = load_source(src, state)
            except Exception as e:
                log(f"::warning::{src} indisponible : {e}")
                continue
            for f in features(sits, src):
                if f["properties"]["id"] in seen:
                    continue
                seen.add(f["properties"]["id"])
                feats.append(f)
            src_info.append({"id": src, "pub": pub.isoformat() if pub else None})
        with gzip.open(cpath, "wt", encoding="utf-8") as fh:
            json.dump(state, fh)
        if not src_info:
            raise SystemExit("Aucune source Bison Futé joignable : trafic.json inchangé (l'appli masque l'info "
                             "trafic quand le fichier a plus de 45 min)")
        if not a.no_snap:
            snap(feats, a.out)

    doc = {"t": NOW.isoformat(timespec="seconds"), "src": src_info, "n": len(feats),
           "lic": "Licence Ouverte 2.0 — Bison Futé / DIR",
           "f": {"type": "FeatureCollection", "features": feats}}
    tmp = os.path.join(a.out, "trafic.json.tmp")
    with open(tmp, "w", encoding="utf-8") as fh:
        json.dump(doc, fh, ensure_ascii=False, separators=(",", ":"))
    os.replace(tmp, os.path.join(a.out, "trafic.json"))
    counts = {}
    for f in feats:
        counts[f["properties"]["k"]] = counts.get(f["properties"]["k"], 0) + 1
    log(f"trafic.json : {len(feats)} événements {counts}")


if __name__ == "__main__":
    main()
