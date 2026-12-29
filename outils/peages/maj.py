#!/usr/bin/env python3
"""Grille des péages (voiture, classe 1) : construit ../../peages.json. Mode d'emploi : README.md du même dossier.

  python3 outils/peages/maj.py                    nouveaux tarifs : télécharge, construit, compare, écrit si tout est normal
  python3 outils/peages/maj.py --osm france.osm.pbf   en plus : relit les gares et tronçons payants d'OpenStreetMap
  options : --sans-reseau (garde les fichiers déjà dans sources/), --accepter (écrit malgré les points « à vérifier »,
            après relecture du rapport ; ne passe jamais outre une erreur)

Bibliothèque standard ; pdftotext (poppler) pour les grilles Sanef et SAPN, osmium pour --osm.
Sortie : 0 écrit ou inchangé, 1 erreur, 2 points à vérifier (rien n'est écrit).
"""
import argparse, collections as C, csv, datetime, json, math, os, re, subprocess, sys, tempfile, unicodedata, urllib.request

ICI = os.path.dirname(os.path.abspath(__file__))
DON, SRC = os.path.join(ICI, 'donnees'), os.path.join(ICI, 'sources')
RACINE = os.path.dirname(os.path.dirname(ICI))
SORTIE, RAPPORT = os.path.join(RACINE, 'peages.json'), os.path.join(SRC, 'rapport.md')
UA = 'LaWatture (+https://github.com/alexkiddos/LaWatture)'
APRR = 'https://www.data.gouv.fr/api/1/datasets/tarifs-autoroutes-aprr/'
VINCI = 'https://public-content.vinci-autoroutes.com/PDF/'
FICHIERS = {'Tarifs_ASF.txt': 'Tarifs-peage-asf/', 'Tarifs_ESCOTA.txt': 'Tarifs-peage-Escota/',
            'Tarifs_Cofiroute_Arcour.txt': 'Tarifs-peage-Cofiroute/', 'Tarifs_Arcos.txt': 'Tarifs-peage-Arcos/',
            'Tarifs_A86.txt': 'Tarifs-Duplex-A86/'}
# nombre de prix attendu par grille (février 2026) : bien moins = fichier tronqué ou format modifié
ATTENDU = {'aprr': 22442, 'asf': 2054, 'cof': 11004, 'esc': 141, 'snf': 1389, 'sapn': 155}
# prix isolés, hors tableaux, dans les grilles Sanef et SAPN : premier montant qui suit le nom
ISOLES = ('VALLEE DE LA HEM', 'LA NEUVILLETTE', 'SURVILLIERS', 'PEAGE DE MONTESSON', 'TARIF REDUIT', 'PEAGE DE CHAMBOURCY')

erreurs, alertes, infos = [], [], []


def lire(nom):
    with open(os.path.join(DON, nom), encoding='utf-8') as f:
        return json.load(f)


def ecrire(nom, x):
    lignes = [json.dumps(e, ensure_ascii=False) for e in x] if isinstance(x, list) else \
             [json.dumps(k, ensure_ascii=False) + ': ' + json.dumps(v, ensure_ascii=False) for k, v in x.items()]
    o, f = ('[', ']') if isinstance(x, list) else ('{', '}')
    with open(os.path.join(DON, nom), 'w', encoding='utf-8') as s:
        s.write(o + '\n' + ',\n'.join(lignes) + '\n' + f + '\n')


def km(a, b):
    """distance en km entre deux points [lon, lat]"""
    return math.hypot((a[0] - b[0]) * math.cos(math.radians(a[1])), a[1] - b[1]) * 111.2


# ---------------------------------------------------------------- téléchargements
def telecharger():
    def get(url):
        with urllib.request.urlopen(urllib.request.Request(url, headers={'User-Agent': UA}), timeout=90) as r:
            return r.read()
    liste = {}
    for r in json.loads(get(APRR))['resources']:
        m = re.match(r'(APRR|AREA)\b.*?(\d{4}-\d{2})', r.get('title') or '')
        if m and (r.get('format') or '').lower() == 'csv':
            liste.setdefault(m[1].lower(), []).append((m[2], r['url']))
    for n in ('aprr', 'area'):
        if not liste.get(n):
            raise RuntimeError(f'data.gouv.fr : aucune grille {n.upper()}')
        date, url = max(liste[n])
        liste[n] = date
        with open(os.path.join(SRC, n + '.csv'), 'wb') as f:
            f.write(get(url))
    for n, dossier in FICHIERS.items():
        with open(os.path.join(SRC, n), 'wb') as f:
            f.write(get(VINCI + dossier + n))
    with open(os.path.join(SRC, 'dates.json'), 'w') as f:
        json.dump(liste, f)


# ---------------------------------------------------------------- lecture des grilles : {'aprr:A|aprr:B': prix}
def grille_aprr():
    """La grille APRR coupe les noms au premier espace (« ST » + « AVOLD … ») : on recolle puis on cherche le bon découpage."""
    propre = lambda s: re.sub(r'\s*\(LIM\.CONC\.?\)', '', s).strip()
    R = list(csv.DictReader(open(os.path.join(SRC, 'aprr.csv'), encoding='utf-8')))
    repere = {'FLEURY-EN-BIERE', 'DIJON-CRIMOLOIS', 'NEMOURS', 'TOURNUS', 'VERDUN', 'AMBERIEU', 'URY'}
    noms = {propre(r['gare_sortie']) for r in R if r['gare_entree'] in repere} | repere
    prix, ouvert, rates = {}, {}, 0
    for r in R:
        t, p = propre(r['gare_entree'] + ' ' + r['gare_sortie']).replace('  ', ' '), float(r['tarif_classe_1'])
        if t.endswith('Système Ouvert'):
            ouvert[t[:-14].strip()] = p
            continue
        d = [(a, t[len(a) + 1:]) for a in noms if t.startswith(a + ' ') and t[len(a) + 1:] in noms]
        if len(d) == 1:
            prix['aprr:%s|aprr:%s' % d[0]] = p
        else:
            rates += 1
    if rates:
        infos.append(f'APRR : {rates} lignes illisibles (noms de gares ambigus)')
    for r in csv.DictReader(open(os.path.join(SRC, 'area.csv'), encoding='utf-8')):
        a, b, p = r['libelle_gare_entree'], r['libelle_gare_sortie'], float(r['tarif_classe_1'])
        if 'Ouvert' in b:
            ouvert[a] = p
        else:
            prix.setdefault(f'aprr:{a}|aprr:{b}', p)
    return prix, ouvert


def grille_vinci(fichier, pre):
    prix = {}
    for r in csv.DictReader(open(os.path.join(SRC, fichier), encoding='utf-8-sig'), delimiter=';'):
        try:
            p = float(r['classe1'].replace(',', '.'))
        except ValueError:
            continue
        a, b = [' '.join(r[x].split()).replace('POURRIÈRES', 'POURRIERES') for x in ('nom_entree', 'nom_sortie')]
        prix[f'{pre}:{a}|{pre}:{b}'] = p
    return prix


def pdf(fichier, *opt):
    return subprocess.run(['pdftotext', '-f', '2', '-l', '2', *opt, os.path.join(SRC, fichier), '-'],
                          capture_output=True, text=True, check=True).stdout


def triangle(fichier, x0, larg, blocs):
    """Grilles triangulaires Sanef et SAPN, page 2 (classe 1). Les cases grisées décalent le texte : la colonne d'un prix se
    lit donc à sa position horizontale, pas à son rang."""
    mots = [(float(a), float(b), float(c), float(d), t.replace('&apos;', "'").replace('&amp;', '&')) for a, b, c, d, t in
            re.findall(r'<word xMin="([\d.]+)" yMin="([\d.]+)" xMax="([\d.]+)" yMax="([\d.]+)">(.*?)</word>', pdf(fichier, '-bbox'))]
    prix = {}
    for y0, y1 in blocs:
        lignes, gares = {}, []
        for m in mots:
            y = (m[1] + m[3]) / 2
            if y0 < y < y1:
                lignes.setdefault(next((k for k in lignes if abs(k - y) < 2.2), y), []).append(m)
        for y in sorted(lignes):
            val, nom = {}, []
            for m in sorted(lignes[y]):
                if re.fullmatch(r'\d+,\d+', m[4]) and not nom:
                    val[int(((m[0] + m[2]) / 2 - x0) / larg)] = float(m[4].replace(',', '.'))
                else:
                    nom.append(m)
            if not nom:
                continue
            t = [nom[0]]
            for m in nom[1:]:                       # le numéro d'autoroute, loin à droite, ne fait pas partie du nom
                if m[0] - t[-1][2] > 14:
                    break
                t.append(m)
            gares.append((round((t[0][0] - x0) / larg), ' '.join(m[4] for m in t), val))
        col = {c: n for c, n, _ in gares}
        for _, n, val in gares:
            for k, p in val.items():
                if k not in col:
                    raise RuntimeError(f'{fichier} : colonne {k} sans gare (ligne « {n} »), mise en page modifiée ?')
                prix[f'{col[k]}|{n}'] = p
    return prix


def grille_sanef():
    k = 72 / 170
    propre = lambda s: re.sub(r'\s+', ' ', re.sub(r'\(.*?\)|N°[\d.]+', '', s)).strip(' /')
    renom = lambda d, pre: {'|'.join(f'{pre}:{propre(x)}' for x in c.split('|')): p for c, p in d.items()}
    s = triangle('sanef.pdf', 14 * k, 32.55 * k, [(265 * k, 603 * k), (663 * k, 1167 * k), (1244 * k, 1826 * k)])
    n = triangle('sapn.pdf', 2.5 * k, 48.35 * k, [(345 * k, 522 * k), (707 * k, 1158 * k)])
    snf, sapn = renom(s, 'snf'), renom(n, 'sapn')
    # SAPN : l'A29 nord est à ticket comme le réseau Sanef ; l'A13, en flux libre, sert seulement aux prix par portique
    a29 = ('LE HAVRE', 'ST-ROMAIN', 'BOLBEC', 'FECAMP', 'YVETOT', 'YERVILLE', 'BEAUTOT', 'ST-SA')
    for c, p in sapn.items():
        if all(x[5:].startswith(a29) for x in c.split('|')):
            snf[c.replace('sapn:', 'snf:')] = p
    isole = {}
    for f in ('sanef.pdf', 'sapn.pdf'):
        texte = sans_accent(pdf(f, '-layout'))
        for nom in ISOLES:
            m = re.search(re.escape(nom) + r'.*?(\d+,\d+)', texte)
            if m:
                isole[nom] = float(m[1].replace(',', '.'))
        m = re.search(r'TTC AU (\d\d)/(\d\d)/(\d{4})', texte)
        dater(f, f'{m[3]}-{m[2]}-{m[1]}' if m else None)
    return snf, sapn, isole


def sans_accent(s):
    return unicodedata.normalize('NFD', s.replace('’', "'")).encode('ascii', 'ignore').decode()


def dernier_fevrier(jour=None):
    jour = jour or datetime.date.today()
    return datetime.date(jour.year if jour >= datetime.date(jour.year, 2, 1) else jour.year - 1, 2, 1).isoformat()


def dater(quoi, date):
    """les péages changent le 1er février : tout ce qui est plus ancien doit être contrôlé (1er janvier pour les tunnels alpins)"""
    if not date or date < dernier_fevrier()[:4] + '-01-01':
        alertes.append(f'{quoi} : tarif du {date or "?"}, antérieur au 1er février {dernier_fevrier()[:4]}')


# ---------------------------------------------------------------- OpenStreetMap
def lire_osm(pbf):
    """Gares (cabines, portiques) et longueurs payantes par route ; compare avec la dernière lecture."""
    with tempfile.TemporaryDirectory() as t:
        a, b = os.path.join(t, 'p.osm.pbf'), os.path.join(t, 'p.jsonl')
        subprocess.run(['osmium', 'tags-filter', pbf, 'w/toll', 'n/barrier=toll_booth', 'n/highway=toll_gantry', '-o', a], check=True)
        subprocess.run(['osmium', 'export', a, '-f', 'geojsonseq', '-x', 'print_record_separator=false', '-o', b], check=True)
        gares, voies = [], []
        for l in open(b, encoding='utf-8'):
            f = json.loads(l)
            p, c = f['properties'], f['geometry']['coordinates']
            if f['geometry']['type'] == 'Point' and (p.get('barrier') == 'toll_booth' or p.get('highway') == 'toll_gantry'):
                gares.append([round(c[0], 6), round(c[1], 6), p.get('name', '').strip(), p.get('operator', '').strip()])
            elif f['geometry']['type'] == 'LineString' and p.get('toll') == 'yes' and 'highway' in p:
                voies.append(([tuple(x) for x in c], (p.get('ref') or p.get('name') or '(sans nom)').replace(' ', '')))
    gares.sort(key=lambda g: (g[2], g[0], g[1]))
    # réseaux payants d'un seul tenant : un réseau sans aucune gare serait compté 0 €
    pere = {}

    def racine(x):
        while pere.setdefault(x, x) != x:
            pere[x] = pere[pere[x]]
            x = pere[x]
        return x
    lg = C.Counter()
    for c, ref in voies:
        lg[ref] += sum(km(p, q) for p, q in zip(c, c[1:]))
        for x in c[1:]:
            pere[racine(x)] = racine(c[0])
    res, noeuds = C.defaultdict(lambda: [0, C.Counter()]), C.defaultdict(set)
    for c, ref in voies:
        L = sum(km(p, q) for p, q in zip(c, c[1:]))
        r = res[racine(c[0])]
        r[0] += L
        r[1][ref] += L
        for x in c:
            noeuds[round(x[0] * 100), round(x[1] * 100)].add(x)
    avec = set()
    for g in gares + [[p['lon'], p['lat']] for p in lire('points-ajoutes.json')]:
        i, j = round(g[0] * 100), round(g[1] * 100)
        for dx in (-1, 0, 1):
            for dy in (-1, 0, 1):
                for x in noeuds.get((i + dx, j + dy), ()):
                    if km(g, x) < .1:
                        avec.add(racine(x))
    muets = {}
    for r, (L, refs) in res.items():
        if L > 1 and r not in avec:
            muets[f'{refs.most_common(1)[0][0]} vers {r[1]:.2f},{r[0]:.2f}'] = round(L, 1)
    troncons = {k: round(v, 1) for k, v in sorted(lg.items()) if v >= .5}
    av = lire('troncons-osm.json') if os.path.exists(os.path.join(DON, 'troncons-osm.json')) else {}
    for k in sorted(set(troncons) | set(av.get('km', {}))):
        x, y = av.get('km', {}).get(k, 0), troncons.get(k, 0)
        if av and abs(x - y) > max(1, .02 * x):
            alertes.append(f'tronçon payant {k} : {x} → {y} km')
    for k, L in sorted(muets.items()):
        if k not in av.get('sans_gare', {}):
            alertes.append(f'réseau payant sans gare : {k} ({L} km) — portique manquant ? voir points-ajoutes.json')
    return gares, {'km': troncons, 'sans_gare': muets}


# ---------------------------------------------------------------- construction
def nz(s):
    """nom comparable entre OpenStreetMap et les grilles"""
    s = re.sub(r'\bS/', ' SUR ', re.sub(r'\((F|O)\)', '', sans_accent(s).upper()))
    s = re.sub(r'[^A-Z0-9]+', ' ', s)
    s = re.sub(r'^(GARE DE )?PEAGE (DE LA |DE L |DU |DES |DE |D )?', '', s)
    s = re.sub(r'^BARRIERE DE (PEAGE )?(DE |D )?', '', s)
    m = {'ST': 'SAINT', 'STE': 'SAINTE', 'N': 'NORD', 'S': 'SUD', 'E': 'EST', 'O': 'OUEST'}
    return ' '.join(m.get(x, x) for x in s.split() if x not in ('LA', 'LE', 'LES', 'L', 'DE', 'DU', 'DES', 'D', 'SUR', 'EN', 'SOUS'))


# exploitants OpenStreetMap acceptés pour chaque grille
EXPL = {'snf': {'SANEF', 'SAPN'}, 'esc': {'ESCOTA'},
        'aprr': {'APRR', 'AREA', 'ATMB', 'ADELAC', 'SFTRF', 'COFIROUTE', 'ARCOUR', 'SANEF', 'ASF'},
        'asf': {'ASF', 'AUTOROUTES DU SUD DE LA FRANCE', 'APRR', 'COFIROUTE', "A'LIENOR"},
        'cof': {'COFIROUTE', 'ARCOUR', 'ALIS', 'ALICORNE', 'APRR', 'ATMB', 'SANEF', 'ASF', 'VINCI'}}


def raccords(P, sapn_a150):
    """Concessions traversées sans s'arrêter : le prix affiché est la somme des deux grilles, jusqu'à la « limite »."""
    g = lambda a, b: P.get(f'{a}|{b}', P.get(f'{b}|{a}'))
    R = {}
    lang = {b if a == 'jof:LANGON' else a: p for c, p in P.items() if 'jof:LANGON' in c for a, b in [c.split('|')]}
    pau = {b if a == 'jof:PAU' else a: p for c, p in P.items() if 'jof:PAU' in c for a, b in [c.split('|')]}
    a62, a64 = 'asf:LIMITE A62-A65', 'asf:LIMITE A64-A65'
    asf = sorted({x for c in P for x in c.split('|') if x.startswith('asf:') and 'LIMITE' not in x})
    nord = {x: g(x, a62) for x in asf if g(x, a62) is not None}
    sud = {x: g(x, a64) for x in asf if g(x, a64) is not None}
    if not nord or not sud:
        erreurs.append('raccord A65 : lignes « LIMITE A62-A65 » / « LIMITE A64-A65 » absentes de la grille ASF')
        return R
    for x, p in nord.items():
        for y, q in lang.items():
            R[f'{x}|{y}'] = round(p + q, 2)
        for z, r in sud.items():
            if z != x and g(x, z) is None:
                R[f'{x}|{z}'] = round(p + lang['jof:PAU'] + r, 2)
    for z, r in sud.items():
        for y, q in pau.items():
            R[f'{z}|{y}'] = round(r + q, 2)
    for c, p in P.items():                          # A150 (Bouville) puis A29 nord
        if c.startswith('snf:') and 'YVETOT' in c:
            a, b = c.split('|')
            R['jof:A150 (BARENTIN)|' + (b if 'YVETOT' in a else a)] = round(p + sapn_a150, 2)
    return R


def construire(gares):
    P, ouvert = grille_aprr()
    n = {'aprr': len(P)}
    for f, pre in (('Tarifs_ASF.txt', 'asf'), ('Tarifs_Cofiroute_Arcour.txt', 'cof'), ('Tarifs_ESCOTA.txt', 'esc')):
        g = grille_vinci(f, pre)
        n[pre] = len(g)
        P.update(g)
    snf, sapn, isole = grille_sanef()
    n.update(snf=len(snf), sapn=len(sapn))
    P.update(snf)
    noms = C.defaultdict(set)
    for c in P:
        for x in c.split('|'):
            noms[x.split(':')[0]].add(x)
    for k, v in n.items():
        infos.append(f'grille {k} : {v} prix')
        if v < .9 * ATTENDU[k]:
            erreurs.append(f'grille {k} : {v} prix lus, {ATTENDU[k]} attendus (fichier tronqué ou format modifié)')

    manuels = lire('prix-manuels.json')
    for k, v in manuels.items():
        dater(f'prix manuel {k} ({v["libelle"]}, {v["source"]})', v['date'])
    for c in lire('concessions.json'):
        dater(f'concession {c["nom"]} ({c["source"]})', c['date'])
        for k, p in c['couples'].items():
            P.setdefault(k, p)

    def prix(ref, ou):
        """référence → euros : 'manuel:x', 'ouvert:NOM', 'isole:NOM', 'grille:A|grille:B' ; un nombre seulement pour 0"""
        if ref == 0:
            return 0
        t, _, c = str(ref).partition(':')
        a, _, b = str(ref).partition('|')
        v = manuels.get(c, {}).get('prix') if t == 'manuel' else ouvert.get(c) if t == 'ouvert' else isole.get(c) if t == 'isole' else \
            (sapn if t == 'sapn' else P).get(ref, (sapn if t == 'sapn' else P).get(f'{b}|{a}'))
        if v is None:
            erreurs.append(f'{ou} : prix « {ref} » introuvable (nom changé dans la grille ?)')
        return v

    P.update(raccords(P, prix('manuel:a150-bouville', 'raccord A150') or 0))
    vv = prix('ouvert:VILLEFRANCHE-VILLE', 'raccord Villefranche')
    P['aprr:VILLEFRANCHE-VILLE|aprr:VILLEFRANCHE-LIMAS'] = vv

    ouvrages = lire('ouvrages.json')
    for o in ouvrages:
        for c, d in (('prix', 'base'), ('creux', 'creux')):
            if isinstance(o.get(c), str):
                o[d] = prix(o.pop(c), 'ouvrages.json / ' + o['n'])
        if 'date' in o:
            dater(f'ouvrage {o["n"]} ({o.pop("source")})', o.pop('date'))
    iou = {o['n']: i for i, o in enumerate(ouvrages)}

    # association gare OpenStreetMap → noms dans les grilles
    alias, pargare, seule = lire('noms-gares.json'), lire('prix-par-gare.json'), lire('prix-si-seule.json')
    idx = C.defaultdict(list)
    for g in noms:
        for x in sorted(noms[g]):
            idx[g, nz(x.split(':', 1)[1])].append(x)
    pos = lire('positions.json')
    vus, points, muettes = set(), [], C.Counter()
    for x, y, nom, expl in gares:
        N = []
        for g in ('aprr', 'cof', 'asf', 'esc', 'snf'):
            if nom and (not expl or expl.upper() in EXPL[g]):
                N += idx.get((g, nz(nom)), [])
        N = list(dict.fromkeys(N + alias.get(nom, [])))
        fixe = prix(pargare[nom], 'prix-par-gare.json / ' + nom) if nom in pargare else None
        ou = next((i for i, o in enumerate(ouvrages) if nom and nom in o.get('osm', [])), None)
        if ou is None and nom in ('', 'Télépéage', 'Péage'):
            ou = next((i for i, o in enumerate(ouvrages) if 'z' in o and km([x, y], [o['z'][1], o['z'][0]]) < o['z'][2]), None)
        # correction propre à cette cabine (à 4 m près)
        k = min(range(len(pos)), key=lambda i: km([x, y], [pos[i]['lon'], pos[i]['lat']]))
        c = pos[k]
        d = km([x, y], [c['lon'], c['lat']])
        if d < .004:
            vus.add(k)
            if 'prix' in c:
                fixe, N = prix(c['prix'], f'positions.json / {c["osm"]}'), c.get('gares', [])
            else:
                fixe, N = None, c['gares']
            nom = c.get('nom', nom)
        points.append([x, y, N, nom, ou, fixe])
    for k, c in enumerate(pos):
        if k not in vus:
            alertes.append(f'correction sans gare : positions.json « {c.get("nom") or c["osm"]} » à {c["lat"]},{c["lon"]} (cabine déplacée ou supprimée dans OpenStreetMap)')
    for p in lire('points-ajoutes.json'):
        points.append([p['lon'], p['lat'], p.get('gares', []), p['nom'], iou[p['ouvrage']] if 'ouvrage' in p else None,
                       prix(p['prix'], 'points-ajoutes.json / ' + p['nom']) if 'prix' in p else None])
    for p in points:
        if p[3] in seule and p[2] and p[5] is None:
            p[5] = prix(seule[p[3]], 'prix-si-seule.json / ' + p[3])
        if p[3] and not p[2] and p[4] is None and p[5] is None:
            muettes[p[3]] += 1

    # une paire par sens suffit quand les deux sens ont le même prix
    utiles = {a for p in points for a in p[2]}
    Q = {}
    for c, p in P.items():
        a, b = c.split('|')
        if a in utiles and b in utiles and Q.get(f'{b}|{a}') != p:
            Q[c] = p
    kms = {}
    with open(os.path.join(RACINE, 'synthese_par_route.csv'), encoding='utf-8') as f:
        for r in csv.DictReader(f, delimiter=';'):
            if r['type_tarif'] == 'lineaire' and float(r['cout_km'] or 0) > 0:
                kms[r['numero_route'].replace(' ', '')] = float(r['cout_km'])
    latin = lambda n: list(csv.reader(open(os.path.join(SRC, n), encoding='latin-1'), delimiter=';'))
    a86 = latin('Tarifs_A86.txt')[1:]
    a355 = [[r[1], float(r[3].replace(',', '.'))] for r in latin('Tarifs_Arcos.txt')[1:] if len(r) > 3 and r[2] == '1' and 'Barri' in r[0]]
    if len(a86) < 200 or len(a355) < 5:
        erreurs.append('grilles horaires A86 / A355 illisibles')
    A79 = ('Le Montet', 'Montbeugny', 'Molinet')      # deux portiques par échangeur : le prix dépend de ceux qui sont franchis
    duo = {n: {l: prix(f'manuel:a79-{n.lower().replace(" ", "-")}-{s}', 'A79') for l, s in (('O', 'ouest'), ('E', 'est'), ('T', 'transit'))}
           for n in A79}
    for n in A79:
        for x in ('Ouest', 'Est'):
            muettes.pop(f'{n} {x}', None)
    return dict(version=1, tarifs=dernier_fevrier(), points=points, prix=dict(sorted(Q.items())), ouvrages=ouvrages, km=kms,
                a86=a86, a355=a355, duo=duo), muettes


# ---------------------------------------------------------------- comparaison
def comparer(av, ap):
    def paires(T):
        return {tuple(sorted(c.split('|'))): p for c, p in T['prix'].items()}
    A, B = paires(av), paires(ap)
    dis, neuf = sorted(set(A) - set(B)), sorted(set(B) - set(A))
    ch = {k: (A[k], B[k]) for k in A if k in B and abs(A[k] - B[k]) > .001}
    infos.append(f'prix entre gares : {len(B)} ({len(neuf)} nouveaux, {len(dis)} disparus, {len(ch)} modifiés)')
    if ch:
        r = sorted((b - a) / a * 100 for a, b in ch.values() if a)
        med = r[len(r) // 2]
        infos.append(f'variation médiane des prix modifiés : {med:+.1f} %')
        for k, (a, b) in sorted(ch.items()):
            if a and abs(b - a) > .3 and abs((b - a) / a * 100 - med) > 8:
                alertes.append(f'variation anormale : {" ↔ ".join(k)} {a} → {b} €')
    perdues = {x for k in dis for x in k} - {x for k in B for x in k}
    for x in sorted(perdues):
        alertes.append(f'gare disparue de la grille ou renommée : {x}')
    cle = lambda T: {(p[0], p[1]): p for p in T['points']}
    X, Y = cle(av), cle(ap)
    if set(X) != set(Y):
        infos.append(f'points de péage : {len(Y)} ({len(set(Y) - set(X))} ajoutés, {len(set(X) - set(Y))} supprimés)')
    for k in sorted(set(X) & set(Y)):
        a, b = X[k][5], Y[k][5]
        if (a is None) != (b is None) or (a and b and abs(a - b) > .3 and abs(b / a - 1) > .1):
            alertes.append(f'bretelle {Y[k][3] or "sans nom"} ({k[1]},{k[0]}) : {a} → {b} €')


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument('--osm', metavar='PBF', help="extrait OpenStreetMap ayant servi au graphe d'itinéraire")
    ap.add_argument('--sans-reseau', action='store_true')
    ap.add_argument('--accepter', action='store_true')
    o = ap.parse_args()
    os.makedirs(SRC, exist_ok=True)
    if not o.sans_reseau:
        telecharger()
    manque = [f for f in ('aprr.csv', 'area.csv', 'sanef.pdf', 'sapn.pdf', *FICHIERS) if not os.path.exists(os.path.join(SRC, f))]
    if manque:
        sys.exit(f'Fichiers absents de {SRC} : {", ".join(manque)}\nSanef et SAPN se téléchargent à la main (voir README.md).')
    dates = os.path.join(SRC, 'dates.json')
    for k, d in (json.load(open(dates)) if os.path.exists(dates) else {}).items():
        dater(f'grille {k.upper()} de data.gouv.fr', d + '-01')

    gares, troncons = lire_osm(o.osm) if o.osm else (lire('gares-osm.json'), None)
    T, muettes = construire(gares)
    connues = set(lire('gares-sans-tarif.json')) if os.path.exists(os.path.join(DON, 'gares-sans-tarif.json')) else set()
    for n in sorted(set(muettes) - connues):
        alertes.append(f'gare sans tarif : « {n} » ({muettes[n]} points) — à relier dans noms-gares.json, ou sans objet')
    ancien = json.load(open(SORTIE, encoding='utf-8')) if os.path.exists(SORTIE) else None
    if ancien:
        comparer(ancien, T)
    pareil = ancien and all(ancien[k] == T[k] for k in T if k != 'tarifs')

    with open(RAPPORT, 'w', encoding='utf-8') as f:
        f.write(f'# Mise à jour des péages, {datetime.date.today():%d/%m/%Y}\n')
        for t, l in (('Erreurs (rien n’est écrit)', erreurs), ('À vérifier', alertes), ('Résumé', infos)):
            f.write(f'\n## {t} ({len(l)})\n\n' + ''.join(f'- {x}\n' for x in dict.fromkeys(l)))
    err, al = list(dict.fromkeys(erreurs)), list(dict.fromkeys(alertes))
    for x in infos:
        print(' ', x)
    for x in err[:20]:
        print('ERREUR', x)
    for x in al[:20]:
        print('À VÉRIFIER', x)
    if len(err) > 20 or len(al) > 20:
        print('  …')
    print(f'{len(err)} erreur(s), {len(al)} point(s) à vérifier — rapport : {RAPPORT}')
    if err:
        sys.exit(1)
    if al and not o.accepter:
        print('Rien n’est écrit. Corriger, ou relire le rapport puis relancer avec --accepter.')
        sys.exit(2)
    if o.osm:
        ecrire('gares-osm.json', gares)
        ecrire('troncons-osm.json', troncons)
    ecrire('gares-sans-tarif.json', sorted(muettes))
    if pareil:
        print('peages.json : déjà à jour')
        return
    with open(SORTIE, 'w', encoding='utf-8') as f:       # une ligne par point et par prix : différences lisibles dans Git
        f.write('{"version":%d,"tarifs":"%s",\n' % (T['version'], T['tarifs']))
        j = lambda x: json.dumps(x, ensure_ascii=False, separators=(',', ':'))
        f.write('"points":[\n' + ',\n'.join(map(j, T['points'])) + '\n],\n')
        f.write('"prix":{\n' + ',\n'.join(f'{j(k)}:{j(v)}' for k, v in T['prix'].items()) + '\n},\n')
        f.write(',\n'.join(f'"{k}":{j(T[k])}' for k in ('ouvrages', 'km', 'a86', 'a355', 'duo')) + '}\n')
    print('écrit :', SORTIE, f'{os.path.getsize(SORTIE) / 1e6:.1f} Mo')


if __name__ == '__main__':
    main()
