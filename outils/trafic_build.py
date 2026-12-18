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
  trafic.json  { t: date de génération, src: [{ id, pub }], n, f: FeatureCollection }
               Une entité par enregistrement de situation : Point, ou LineString de « from » à « to »
               (deux points du flux : segment droit, pas le tracé exact de la route).
               Propriétés : k (catégorie), ty (type DATEX), r (route), d (description du gestionnaire, non modifiée),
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
import urllib.request
import xml.etree.ElementTree as ET
from datetime import datetime, timedelta, timezone

BASE = "https://tipi.bison-fute.gouv.fr/bison-fute-ouvert/publicationsDIR/Evenementiel-DIR/grt/"
# RRN : routes nationales et autoroutes non concédées (toutes les DIR) ; DIRIF : Île-de-France ; CD22 : Côtes-d'Armor
SOURCES = ["RRN", "DIRIF", "CD22"]
UA = {"User-Agent": "alexkiddos-lawatture-trafic/1.0 (+https://github.com/alexkiddos/LaWatture)"}
MAX_DELTAS = 400          # mises à jour rejouées au plus par source (≈ 1 par minute)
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
    """Fichiers de mise à jour du dossier : [(numéro, nom)] triés."""
    html = get(BASE + src + "/").decode("utf-8", "replace")
    files = sorted({int(n) for n in re.findall(r'href="(\d+)\.xml"', html)})
    return files


def ended(sit):
    for r in kids(sit, "situationRecord"):
        lm = first(r, "lifeCycleManagement")
        if lm is not None and any((text(lm, k) or "").lower() == "true" for k in ("end", "cancel")):
            return True
    return False


def load_source(src):
    pub, sits = parse(get(BASE + src + "/content.xml", timeout=120))
    nums = listing(src)[-MAX_DELTAS:]
    replayed = 0
    # on remonte depuis la fin jusqu'aux fichiers antérieurs à content.xml, puis on rejoue dans l'ordre
    newer = []
    for n in reversed(nums):
        try:
            p, s = parse(get(f"{BASE}{src}/{n}.xml", timeout=30))
        except Exception as e:      # fichier remplacé entre-temps, réponse tronquée… : on passe
            log(f"  {src}/{n}.xml ignoré : {e}")
            continue
        if pub and p and p <= pub:
            break
        newer.append((p, s))
    for p, s in reversed(newer):
        for sid, el in s.items():
            sits[sid] = el
            replayed += 1
        if p and (not pub or p > pub):
            pub = p
    for sid in [k for k, el in sits.items() if ended(el)]:
        del sits[sid]
    log(f"{src} : {len(sits)} situations, {replayed} mises à jour rejouées, publication {pub}")
    return pub, sits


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


def features(sits, src):
    out = []
    for sid, sit in sits.items():
        sev = text(sit, "overallSeverity")
        for rec in kids(sit, "situationRecord"):
            if (text(rec, "validityStatus") or "") == "suspended":
                continue
            deb = when(text(rec, "overallStartTime"))
            fin = when(text(rec, "overallEndTime"))
            if deb and deb > NOW + timedelta(minutes=5):    # prévu, pas encore commencé
                continue
            if fin and fin < NOW:
                continue
            geom = geometry(rec)
            if not geom:
                continue
            ty = (rec.get(XSI) or "").split(":")[-1]
            sub = next((c.text for c in rec if local(c.tag).endswith("Type") and c.text and local(c.tag) != "probabilityOfOccurrence"), None)
            p = {
                "id": rec.get("id") or sid,
                "k": category(ty, rec),
                "ty": f"{ty}/{sub}" if sub else ty,
                "r": road(text(rec, "roadNumber")),
                "d": "\n".join(comments(rec, "description")),
                "l": " · ".join(comments(rec, "locationDescriptor")[:2]),
                "deb": deb.isoformat() if deb else None,
                "fin": fin.isoformat() if fin else None,
                "maj": text(rec, "situationRecordVersionTime"),
                "sev": sev,
                "src": text(rec, "sourceIdentification") or src,
            }
            q, v = text(rec, "queueLength"), text(rec, "temporarySpeedLimit")
            if q:
                p["q"] = int(float(q))
            if v:
                p["v"] = int(float(v))
            out.append({"type": "Feature", "geometry": geom, "properties": {k: x for k, x in p.items() if x not in (None, "")}})
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", required=True)
    ap.add_argument("--file", action="append", help="fichier(s) DATEX local(aux), dans l'ordre (tests)")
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
        seen = set()
        for src in SOURCES:
            try:
                pub, sits = load_source(src)
            except Exception as e:
                log(f"::warning::{src} indisponible : {e}")
                continue
            for f in features(sits, src):
                if f["properties"]["id"] in seen:
                    continue
                seen.add(f["properties"]["id"])
                feats.append(f)
            src_info.append({"id": src, "pub": pub.isoformat() if pub else None})
        if not src_info:
            raise SystemExit("Aucune source Bison Futé joignable : trafic.json inchangé")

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
