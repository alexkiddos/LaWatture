// Contrôle de peages.json sur de vrais tracés (serveur d'itinéraire de LaWatture, une requête à la fois).
//   node outils/peages/tester.mjs              trajets de donnees/essais.json, aller et retour : tout écart avec le prix enregistré est affiché
//   node outils/peages/tester.mjs --accepter   enregistre les prix obtenus (après relecture, par exemple le 1er février)
//   node outils/peages/tester.mjs --masse      trajets entre gares voisines de toute la France : liste les gares sans prix (~10 min)
//   GH=http://localhost:8989 node …            autre serveur (graphe en préparation)
import fs from 'fs';
import '../../js/peages.js';
const { creer } = globalThis.LW2.peages;
const lire = (f) => JSON.parse(fs.readFileSync(new URL(f, import.meta.url)));
const GH = process.env.GH || 'https://api.lawatture.fr', opt = process.argv[2] || '';
const T = lire('../../peages.json'), calcul = creer(T), DATE = new Date(2026, 11, 29, 11);   // mardi 11 h : tarifs horaires toujours comparables

async function route(a, b) {      // [lon, lat]
  const r = await fetch(GH + '/route', { method: 'POST', headers: { 'content-type': 'application/json' }, body: JSON.stringify({
    points: [a, b], profile: 'car', snap_preventions: ['motorway', 'trunk', 'tunnel', 'bridge', 'ferry'], instructions: false, points_encoded: false, details: ['toll', 'street_ref'] }) });
  return (await r.json()).paths?.[0];
}
const eur = (r) => +(r.sur + r.eurKm).toFixed(2), txt = (r) => r.lignes.map((l) => `${l.n || '(sans nom)'} ${l.eur ?? '?'}`).join(' ; ');

if (opt === '--masse') {
  const km = (a, b) => Math.hypot((a[0] - b[0]) * 76, (a[1] - b[1]) * 111), G = [];
  for (const p of T.points) if ((p[2].length || p[5] != null) && !G.some((g) => km(g, p) < 2)) G.push(p);
  let s = 7, n = 0, ok = 0, tot = 0, est = 0; const alea = () => (s = (s * 1103515245 + 12345) % 2147483648) / 2147483648;
  const V = [[0, 3], [3, 0], [0, -3], [-3, 0]], dep = (p, v) => [p[0] + v[0] / 76, p[1] + v[1] / 111], C = {};
  for (const [i, g] of G.entries()) {
    const o = G.filter((h) => h !== g).sort((x, y) => km(x, g) - km(y, g));
    for (const h of [o[0], o[1], o[2], o[3 + Math.floor(alea() * 25)], o[3 + Math.floor(alea() * 60)]]) {
      const p = await route(dep(g, V[i % 4]), dep(h, V[(i + 1) % 4])).catch(() => null);
      if (!p) continue;
      const q = p.points.coordinates; let m = 0;
      for (const [a, b, v] of p.details.toll) if (v === 'all') for (let k = a; k < b; k++) m += km(q[k], q[k + 1]);
      if (m < 1) continue;
      const r = calcul(p, DATE); n++; tot += m;
      if (r.eurKm) { est += r.mKm / 1000; const c = r.lignes.filter((l) => l.eur == null).map((l) => l.n).join(' / '); (C[c] ??= []).push(`${dep(g, V[i % 4]).map((x) => x.toFixed(3))} → ${dep(h, V[(i + 1) % 4]).map((x) => x.toFixed(3))}`); } else ok++;
    }
  }
  for (const [c, l] of Object.entries(C).sort((a, b) => b[1].length - a[1].length)) console.log(`sans prix : ${c} (${l.length} trajets, ex. lon,lat ${l[0]})`);
  console.log(`${n} trajets payants, ${ok} entièrement tarifés (${(100 * ok / n).toFixed(1)} %), ${(100 * est / tot).toFixed(1)} % des km payants estimés`);
} else {
  const E = lire('donnees/essais.json'); let ecarts = 0, estimes = 0;
  for (const e of E) for (const [cle, a, b] of [['aller', e.A, e.B], ['retour', e.B, e.A]]) {
    const p = await route([a[1], a[0]], [b[1], b[0]]); if (!p) { console.log('pas de tracé', e.n, cle); ecarts++; continue; }
    const r = calcul(p, DATE); if (r.eurKm) { estimes++; if (opt === '--accepter') console.log(`estimé ≈ : ${e.n} (${cle}) ${txt(r)}`); }
    if (e[cle] !== eur(r)) { ecarts++; console.log(`${e.n} (${cle}) : ${e[cle] ?? '–'} → ${eur(r)} € | ${txt(r)}`); }
    if (opt === '--accepter') e[cle] = eur(r);
  }
  console.log(`${E.length * 2} trajets, ${ecarts} écarts, ${estimes} avec une part estimée`);
  if (opt === '--accepter') fs.writeFileSync(new URL('donnees/essais.json', import.meta.url), '[\n' + E.map((x) => JSON.stringify(x)).join(',\n') + '\n]\n');
  else process.exitCode = ecarts ? 1 : 0;
}
