#!/usr/bin/env python3
"""Zones de vigilance : vigilance.json depuis la liste des radars fixes du ministère de l'Intérieur.

Source : « Liste des radars fixes en France » (data.gouv.fr, Licence Ouverte 2.0), mise à jour une fois par an.

Le code de la route interdit de signaler l'emplacement des radars (décret du 4 janvier 2012) ; les aides à la
conduite signalent à la place des zones de danger d'au moins 4 km sur autoroute, 2 km hors agglomération et
300 m en agglomération. vigilance.json ne contient donc AUCUNE position de radar ni aucun type d'appareil :
chaque radar devient un disque (centre, rayon) dont le centre est décalé au hasard, de sorte que :
  - le radar est quelque part dans le disque, jamais au centre ;
  - une route qui passe par le radar traverse le disque sur au moins la longueur de zone voulue
    (corde la plus courte passant à une distance ≤ r/2 du centre : 2·√(r² − r²/4) = 1,73 r ≥ L avec r = 0,6 L).
L'appli ne retient que la portion de son tracé qui traverse un disque.

Le tirage au hasard n'est refait que si la source change (une fois par an) : sans quoi, en comparant les tirages
successifs, on retrouverait le centre. vigilance.json reste inchangé tant que la source n'a pas bougé.

Bibliothèque standard seulement. --file pour essayer sur un CSV local.
"""
import argparse, csv, io, json, math, os, secrets, sys, time, urllib.request

DATASET = "https://www.data.gouv.fr/api/1/datasets/liste-des-radars-fixes-en-france/"
UA = "LaWatture (+https://github.com/alexkiddos/LaWatture)"
# longueur de zone (m) : autoroute / route / ville (300 m est le minimum légal en agglomération, on prend 500 m)
L_AUTOROUTE, L_ROUTE, L_VILLE = 4000, 2000, 500


def get(url, timeout=60):
    req = urllib.request.Request(url, headers={"User-Agent": UA})
    with urllib.request.urlopen(req, timeout=timeout) as r:
        return r.read()


def latest_csv():
    """URL et date du CSV le plus récent du jeu de données."""
    d = json.loads(get(DATASET))
    res = [r for r in d.get("resources", []) if (r.get("format") or "").lower() == "csv"]
    if not res:
        raise RuntimeError("aucun CSV dans le jeu de données")
    res.sort(key=lambda r: r.get("last_modified") or "", reverse=True)
    return res[0]["url"], res[0].get("last_modified")


def longueur(typ, vma):
    if vma and vma >= 110:
        return L_AUTOROUTE
    if typ == "ETFR" or (vma and vma <= 50):     # feux rouges : en ville
        return L_VILLE
    return L_ROUTE


def zones(text):
    rows = list(csv.reader(io.StringIO(text), delimiter=";"))
    out = []
    rnd = secrets.SystemRandom()
    for r in rows[1:]:
        if len(r) < 6:
            continue
        try:
            lat, lon = float(r[4]), float(r[5])
        except ValueError:
            continue
        if not (-90 <= lat <= 90 and -180 <= lon <= 180) or (lat == 0 and lon == 0):
            continue
        typ = r[1].strip().upper()
        try:
            vma = int(r[3].strip())
        except ValueError:
            vma = None
        L = longueur(typ, vma)
        rad = 0.6 * L
        # décalage du centre : entre 10 % et 50 % du rayon, direction quelconque
        dist, ang = rad * rnd.uniform(0.10, 0.50), rnd.uniform(0, 2 * math.pi)
        dlat = dist * math.cos(ang) / 110540
        dlon = dist * math.sin(ang) / (111320 * math.cos(math.radians(lat)))
        z = {"c": [round(lon + dlon, 4), round(lat + dlat, 4)], "r": int(round(rad))}
        if vma:
            z["v"] = vma                          # limitation au droit de la zone (rappel au conducteur)
        out.append(z)
    rnd.shuffle(out)                              # l'ordre du fichier source ne dit rien non plus
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", default="out")
    ap.add_argument("--file", help="CSV local (essai)")
    a = ap.parse_args()
    os.makedirs(a.out, exist_ok=True)
    dest = os.path.join(a.out, "vigilance.json")
    if a.file:
        src, maj = os.path.basename(a.file), None
        raw = open(a.file, "rb").read()
    else:
        src, maj = latest_csv()
        try:
            old = json.load(open(dest))
            if old.get("src") == src:
                print(f"vigilance.json : source inchangée ({src}), rien à faire")
                return 0
        except (OSError, ValueError):
            pass
        raw = get(src)
    text = raw.decode("utf-8-sig", errors="replace")
    if "\ufffd" in text:
        text = raw.decode("latin-1")
    z = zones(text)
    if len(z) < 1000:
        print(f"vigilance.json : seulement {len(z)} zones, source suspecte, fichier conservé", file=sys.stderr)
        return 1
    j = {"t": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()), "src": src, "maj": maj,
         "licence": "Licence Ouverte 2.0 (ministère de l'Intérieur)", "zones": z}
    tmp = dest + ".tmp"
    with open(tmp, "w") as f:
        json.dump(j, f, separators=(",", ":"), ensure_ascii=False)
    os.replace(tmp, dest)
    print(f"vigilance.json : {len(z)} zones ({os.path.getsize(dest) // 1024} ko)")
    return 0


if __name__ == "__main__":
    sys.exit(main())
