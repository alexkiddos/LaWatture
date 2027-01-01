// Fait tourner js/guidage.js (le moteur du site) sur des trajets d'essai et enregistre ce qu'il répond à chaque
// position. PariteTest.kt rejoue les mêmes positions dans le moteur Kotlin et exige les mêmes réponses.
// Usage : node android/outils/parite.mjs
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
const ici = path.dirname(fileURLToPath(import.meta.url)), racine = path.join(ici, '../..');
let dit = [], horloge = 0;
globalThis.window = globalThis;
globalThis.SpeechSynthesisUtterance = class { constructor(t) { this.text = t; } };
globalThis.speechSynthesis = { cancel() {}, speak(u) { dit.push(u.text); }, getVoices: () => [] };
Object.defineProperty(globalThis, 'performance', { value: { now: () => horloge }, configurable: true });
// fichier du dépôt, exécuté tel quel
(0, eval)(fs.readFileSync(path.join(racine, 'js/guidage.js'), 'utf8'));
const GD = globalThis.LW2.guidage;

// hasard reproductible
let g = 7; const alea = () => (g = (g * 16807) % 2147483647) / 2147483647;
const pas = (p, cap, m) => [p[0] + Math.sin(cap * Math.PI / 180) * m / (111195 * Math.cos(p[1] * Math.PI / 180)), p[1] + Math.cos(cap * Math.PI / 180) * m / 111195];
function trajet(n, vitesse) {
  const c = [[2.35, 48.85]], ins = [], ref = [], lim = [], ronds = []; let cap = 40, a = 0;
  const signes = [0, 2, -2, 1, -1, 3, -3, 7, -7, 6, -98, 6, 2, -2, 0, 9];
  const virage = { 0: 0, 2: 85, '-2': -90, 1: 25, '-1': -20, 3: 140, '-3': -135, 7: 12, '-7': -15, 6: 60, '-98': 178, 9: 70 };
  for (let k = 0; k < n; k++) {
    const s = k ? signes[1 + Math.floor(alea() * (signes.length - 1))] : 0; cap += (s || !k ? virage[s] : 55) + (s === 6 ? alea() * 160 - 80 : 0);
    if (s === 6) for (let j = 0; j < 4; j++) c.push(pas(c.at(-1), cap - 60 + j * 30, 8));
    // un rond-point sur trois sans détail « roundabout », comme dans les anciens trajets enregistrés
    if (s === 6 && k % 3) ronds.push([a, a + 4, true]);
    const L = alea() < .25 ? 60 + alea() * 70 : 300 + alea() * vitesse * 110;
    let d = 0; while (d < L) { const m = 15 + alea() * 60; cap += alea() * 6 - 3; c.push(pas(c.at(-1), cap, m)); d += m; }
    if (alea() < .2) c.push(c.at(-1).slice());                       // points confondus, comme en renvoie GraphHopper
    const b = c.length - 1, num = ['', 'A 13', 'D613', 'N 12;E 46', ''][Math.floor(alea() * 5)], rue = ['Rue de la Gare', '', 'Avenue de Caen', 'Quai n° 3'][Math.floor(alea() * 4)];
    ins.push({ sign: s, text: '', street_name: rue, ...(k % 4 === 1 ? { street_destination: ['Lyon, Dijon, Auxerre', 'Toutes directions;Paris;Étape-sur-Mer', 'Caen'][k % 3], street_destination_ref: k % 8 === 1 ? 'A 6' : '', motorway_junction: ['', 'Sortie 21 · Caen', 'Sortie 9a · Porte de Bretagne'][(k >> 2) % 3] } : k % 7 === 3 ? { motorway_junction: ['Sortie 3a · Porte d’Angleterre', 'La Haie Tondue', 'Sortie 12'][(k / 7 | 0) % 3] } : {}), ...(s === 6 && alea() < .8 ? { exit_number: 1 + Math.floor(alea() * 6) } : {}), interval: [a, b], distance: L, time: L / vitesse * 1000 });
    if (num) ref.push([s === 6 && k % 3 ? a + 4 : a, b, num]);          // l'anneau n'a pas de numéro
    lim.push([a, b, [null, 50, 80, 110, 130][Math.floor(alea() * 5)]]); a = b;
  }
  const z = c.length - 1, m = ins[Math.floor(n / 2)].interval[1];
  const i5 = ins.findIndex(x => x.interval[0] === m); ins.splice(i5, 0, { sign: 5, text: '', street_name: '', interval: [m, m], distance: 0, time: 0 });
  ins.push({ sign: 4, text: '', street_name: '', interval: [z, z], distance: 0, time: 0 });
  // un trajet sur deux : l'étape est un détour , entre deux rangs du tracé
  const det = n % 4 ? { ea: ins[i5 - 2].interval[0], eb: ins[Math.min(ins.length - 2, i5 + 2)].interval[1] } : {};
  return { path: { distance: ins.reduce((t, x) => t + x.distance, 0), time: ins.reduce((t, x) => t + x.time, 0), points: { coordinates: c }, snapped_waypoints: { coordinates: [c[0], c[m], c[z]] }, instructions: ins, details: { street_ref: ref, max_speed: lim, toll: [], roundabout: ronds } },
    stops: [{ name: 'Étape', lon: c[m][0], lat: c[m][1], wp: 1, ...det }, { name: 'Arrivée', lon: c[z][0], lat: c[z][1], wp: 2, final: true }] };
}
const cas = [[14, 12, 'ville'], [10, 24, 'route'], [6, 33, 'autoroute'], [24, 9, 'virages']].map(([n, v, nom]) => {
  const t = trajet(n, v), ev = []; let st;
  horloge = 1000; dit = [];
  const S = new GD.Session({ ...t, onState: x => { st = x; }, onEvent: (e) => { if (e !== 'say' && e !== 'maneuver') ev.push(e); } });
  S.update(true); const depart = dit.splice(0), R = S.R, pos = []; let s = 0, ecart = 0, sens = 0;
  for (let k = 0; k < 5000 && !S.arrived; k++) {
    if (k === 60) ecart = 14; if (k === 110) sens = 8;                // une sortie du tracé, puis un contresens
    const P = GD.pointAt(R, s); let ll = P.ll, cap = P.brg, vit = v * (.7 + alea() * .5);
    if (ecart > 0) { ll = pas(ll, cap + 90, (15 - ecart) * 25); ecart--; } else if (sens > 0) { s = Math.max(0, s - vit); cap = (cap + 180) % 360; sens--; } else s = Math.min(R.total, s + vit);
    ll = pas(ll, alea() * 360, alea() * 4);
    const f = { lon: ll[0], lat: ll[1], acc: alea() < .03 ? 95 : 5 + alea() * 10, speed: alea() < .05 ? null : vit, heading: alea() < .05 ? null : cap, t: k * 1000 };
    horloge += 1000; S.fix(f);
    pos.push({ f, r: { s: st.s, k: st.x ? st.x.k : -1, dist: st.dist, apres: st.after ? st.after.k : -1, v: st.v, limite: st.lost ? 0 : st.limit, perdu: st.lost || '', arrive: st.arrived, destT: st.destT, destD: st.destD, proT: st.nextT }, dit: dit.splice(0), ev: ev.splice(0) });
  }
  return { nom, ...t, depart, tangentes: [0, .1, .25, .5, .77, 1].map(k => [R.total * k, 6 + 8 * k, GD.tangent(R, R.total * k, 6 + 8 * k)]), consignes: R.ins.map(x => ({ fleche: GD.arrowOf(R, x) || [], fin: x.out, det: !!x.det, dir: x.dir, num: x.num, nom: x.nom, ref: x.ref, zoom: [GD.zoomOf(x, 100, 5), GD.zoomOf(x, 200, 30), GD.zoomOf(x, 300, 5), GD.zoomOf(x, 300, 30), GD.zoomOf(x, 420, 11, true), GD.zoomVitesse(3 + x.d % 30), 3 + x.d % 30], genre: GD.icon(x), delta: x.delta, phrase: GD.phrase(x), futur: GD.phrase(x, true) })), total: R.total, temps: R.time, positions: pos };
});
const dites = [12, 87, 240, 310, 949, 950, 1000, 1500, 1950, 2000, 12340].map(d => [d, GD.sayDist(d)]);
// Réseaux regroupés et filtres : le code même de js/app.js, sur des noms qui couvrent tous ses cas (LW_STATIONS : vrai stations.json)
const app = fs.readFileSync(path.join(racine, 'js/app.js'), 'utf8');
const extrait = (a, b) => { const i = app.indexOf(a), j = app.indexOf(b, i); if (i < 0 || j < 0) throw new Error('js/app.js a changé : ' + a); return app.slice(i, j); };
const noms = process.env.LW_STATIONS ? JSON.parse(fs.readFileSync(process.env.LW_STATIONS, 'utf8')).nets
  : ['Electra', 'Electra A7', 'ELECTRA', 'Électra', 'Electrabel', '50five', '50five-S Agen, centre', 'IZIVIA', 'IZIVIA FAST', 'Izivia Grand Lyon', 'TotalEnergies', 'TotalEnergies Marketing', 'TotalEnergies (Paris)', 'Parking', 'Parking Indigo',
    'Ville', 'Ville de Lyon', 'Ionity', 'IONITY GmbH', 'AB', 'AB Charge', 'Œuvre', 'Réseau  double', 'Réseau double\u00a0Nord', 'Tesla', 'Tesla Supercharger', 'E.Leclerc', 'E.Leclerc,Rouen', 'İstanbul'];
const stations = noms.map((n, i) => ({ nets: i % 5 === 4 ? [n, noms[i - 1]] : [n], kw: [7, 22, 49, 50, 149, 150, 300][i % 7], stalls: [1, 4, 8, 12, 20][i % 5] }));
const filtrer = new Function('stations', 'filters', 'store', `${extrait('  const NO_GROUP', '  let me = null;')}${extrait('  function speedClass', '\n')}
  const isFast = s => s.kw >= 50; buildNetGroups();
  ${extrait('const passOthers =', 'function zoneCounts')}
  const ok = s => passOthers(s) && netOk(s) && (filters.speed || isFast(s));
  return { groupes: stations.flatMap(s => s.nets.map(n => [n, grp(n)])), gardes: stations.map(s => ok(s) ? 1 : 0) };`);
const base = { speed: 0, minStalls: 0, nets: [], netMode: 'only' }, essais = [{}, { speed: 1 }, { speed: 2 }, { speed: 3 }, { speed: 4 }, { minStalls: 8 }, { nets: noms.slice(1, 2) }, { nets: [noms[1], noms[noms.length - 4]], netMode: 'exclude' }, { speed: 2, minStalls: 4, nets: noms.slice(0, 12) }]
  .map(f => { const filtre = { ...base, ...f }; return { filtre: JSON.parse(JSON.stringify(filtre)), ...filtrer(stations, filtre, { set() {} }) }; });
const reseaux = { stations, groupes: essais[0].groupes, essais: essais.map(({ filtre, gardes }) => ({ filtre, gardes })) };
// péages : trajets inventés d'une gare à l'autre avec la vraie grille, à plusieurs dates (tarifs horaires, fériés)
(0, eval)(fs.readFileSync(path.join(racine, 'js/peages.js'), 'utf8'));
const grille = JSON.parse(fs.readFileSync(path.join(racine, 'peages.json'), 'utf8')), prixDe = globalThis.LW2.peages.creer(grille);
const DATES = ['2026-12-29T11:00:00', '2027-07-14T17:20:00', '2027-03-26T08:10:00', '2027-09-18T23:40:00', '2027-04-05T14:30:00'];
const duo = grille.points.filter(p => / (Ouest|Est)$/.test(p[3]) && grille.duo[p[3].replace(/ (Ouest|Est)$/, '')]);
// PEAGES_TRACES : fichier facultatif de vrais tracés [{ c: coordonnées, d: détails }]
const vrais = process.env.PEAGES_TRACES ? JSON.parse(fs.readFileSync(process.env.PEAGES_TRACES, 'utf8')) : [];
const essaiPeage = (k) => {
  if (vrais[k]) return { coordinates: vrais[k].c, details: vrais[k].d };
  const src = k % 5 === 0 ? grille.points.filter(p => p[4] != null) : k % 11 === 0 ? duo : grille.points, a = src[Math.floor(alea() * src.length)];
  const pres = grille.points.filter(p => Math.hypot(p[0] - a[0], p[1] - a[1]) < 1.2), c = [[a[0] - .02, a[1] - .01]];
  for (let n = 0; n < 2 + k % 5; n++) {
    const p = n ? pres[Math.floor(alea() * pres.length)] : a, u = alea() * 7;
    c.push([p[0] - .002 * Math.cos(u), p[1] - .002 * Math.sin(u)], [p[0] + .002 * Math.cos(u), p[1] + .002 * Math.sin(u)]);
    if (alea() < .15) c.push([p[0] - .002 * Math.cos(u), p[1] - .002 * Math.sin(u)]);                            // demi-tour à la gare
  }
  const z = c.length - 1, m = 1 + Math.floor(alea() * (z - 1));
  return { coordinates: c, details: { toll: alea() < .7 ? [[0, z, 'all']] : [[0, m, 'all'], [m, z, 'no']], street_ref: [[0, m, ['A 13', 'A6;E 15', 'N 12'][k % 3]], [m, z, 'A 7']] } };
};
const peages = Array.from({ length: vrais.length || 300 }, (_, k) => {
  const { coordinates, details } = essaiPeage(k), p = { distance: 0, time: 0, points: { coordinates }, details };
  return { path: p, prix: DATES.map(d => { const r = prixDe(p, new Date(d)); return [d, r.sur, r.eurKm]; }) };
});
console.log(`péages : ${peages.length} trajets, ${peages.filter(p => p.prix[0][1] > 0).length} avec un prix, ${peages.filter(p => p.prix[0][2] > 0).length} estimés en partie, ${peages.filter(p => p.prix.some(q => q[1] !== p.prix[0][1])).length} selon la date`);
const dest = path.join(ici, '../app/src/test/resources/parite.json');
fs.mkdirSync(path.dirname(dest), { recursive: true }); fs.writeFileSync(dest, JSON.stringify({ dites, cas, reseaux, peages }));
console.log(`${noms.length} réseaux, ${essais.map(e => e.gardes.reduce((a, b) => a + b)).join(' ')} bornes gardées selon le filtre`);
console.log(cas.map(c => `${c.nom} : ${c.positions.length} positions, ${c.positions.flatMap(p => p.dit).length} annonces, ${c.positions.flatMap(p => p.ev).join(' ')}`).join('\n'));
