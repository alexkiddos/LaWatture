// Prix des péages d'un tracé (voiture, classe 1, sans badge) d'après peages.json. Explications : README.md du même dossier.
//   const calcul = creer(grille); calcul(chemin, date) → { sur, eurKm, mKm, lignes }
//   chemin : réponse de GraphHopper (points_encoded: false, details: ['toll', 'street_ref'])
//   sur : euros tirés des grilles ; eurKm : euros estimés au kilomètre sur les mKm mètres sans tarif (à afficher « ≈ »)
export function creer(T, def = .105) {
  const G = new Map(); T.points.forEach((p, i) => { const k = Math.floor(p[0] * 100) + ',' + Math.floor(p[1] * 100); G.has(k) ? G.get(k).push(i) : G.set(k, [i]); });
  const px = (A, B) => { for (const a of A) for (const b of B) { const p = T.prix[a + '|' + b] ?? T.prix[b + '|' + a]; if (p != null) return { a, b, p }; } return null; };
  // jours fériés (Pâques : algorithme de Meeus) ; alsace : Vendredi saint et 26 décembre en plus
  const ferie = (d, alsace) => { const y = d.getFullYear(), a = y % 19, b = y / 100 | 0, c = y % 100, h = (19 * a + b - (b >> 2) - ((b - ((b + 8) / 25 | 0) + 1) / 3 | 0) + 15) % 30, l = (32 + 2 * (b % 4) + 2 * (c >> 2) - h - c % 4) % 7, m = (a + 11 * h + 22 * l) / 451 | 0, n = h + l - 7 * m + 114, p = new Date(y, (n / 31 | 0) - 1, n % 31 + 1), q = Math.round((new Date(y, d.getMonth(), d.getDate()) - p) / 864e5), k = (d.getMonth() + 1) * 100 + d.getDate();
    return [1, 39, 50].includes(q) || [101, 501, 508, 714, 815, 1101, 1111, 1225].includes(k) || !!alsace && (q === -2 || k === 1226); };
  const saison = (o, d) => { const hr = d.getHours(); if (o.creux && d.getDay() % 6 && !ferie(d) && ((hr >= 10 && hr < 16) || hr >= 21 || hr < 6)) return o.creux; const j = String(d.getMonth() + 1).padStart(2, '0') + '-' + String(d.getDate()).padStart(2, '0'); for (const [u, v, p] of o.p || []) if (j >= u && j <= v) return p; return o.base; };
  // Duplex A86 : tarif selon jour, heure et sens (sans badge) ; colonnes 4 à 9 : R-Vauc, R-Vél, Vauc-R, Vauc-Vél, Vél-Vauc, Vél-R
  const h2 = s => { const m = /(\d+)H(\d*)/.exec(s); return +m[1] + (+m[2] || 0) / 60; };
  const a86 = (d, sud) => { const j = ['Dimanches', 'Lundi', 'Mardi', 'Mercredi', 'Jeudi', 'Vendredi', 'Samedi'][ferie(d) ? 0 : d.getDay()], h = d.getHours() + d.getMinutes() / 60; const l = T.a86.find(r => r[0].startsWith(j) && r[1] === 'non' && h >= h2(r[2]) && h < h2(r[3])); return l && parseFloat(l[sud ? 5 : 9].replace(',', '.')); };
  // A355 : libellés officiels « du lundi au jeudi, de 09h00 à 15h29, les samedis de… »
  const JS = { lundi: 1, mardi: 2, mercredi: 3, jeudi: 4, vendredi: 5, samedi: 6, dimanche: 0 };
  const a355 = d => { const j = ferie(d, 1) ? 0 : d.getDay(), m = d.getHours() * 60 + d.getMinutes(); for (const [t, p] of T.a355) { let js = null;
    for (const x of t.toLowerCase().matchAll(/tous les jours|du lundi au (\w+?)(?=\s*de|,| )|les (vendredi|samedi|dimanche)s?|(?:et )?de\s*(\d+)h(\d+) à (\d+)h(\d+)/g)) {
      if (x[3] != null) { if (js?.includes(j) && m >= x[3] * 60 + +x[4] && m <= x[5] * 60 + +x[6]) return p; }
      else js = x[0].startsWith('tous') ? [0, 1, 2, 3, 4, 5, 6] : x[1] ? [1, 2, 3, 4, 5, 6].filter(k => k <= JS[x[1]]) : [JS[x[2]]]; } } };
  return function (path, date = new Date(), seuil = 3) {
    const c = path.points.coordinates, cum = [0], best = new Map();
    for (let i = 1; i < c.length; i++) {
      const a = c[i - 1], b = c[i], kx = Math.cos(a[1] * Math.PI / 180) * 111320, ky = 111200, ux = (b[0] - a[0]) * kx, uy = (b[1] - a[1]) * ky, L = Math.hypot(ux, uy), m = 1e-4;
      for (let X = Math.floor((Math.min(a[0], b[0]) - m) * 100); X <= Math.floor((Math.max(a[0], b[0]) + m) * 100); X++) for (let Y = Math.floor((Math.min(a[1], b[1]) - m) * 100); Y <= Math.floor((Math.max(a[1], b[1]) + m) * 100); Y++)
        for (const j of G.get(X + ',' + Y) || []) { const vx = (T.points[j][0] - a[0]) * kx, vy = (T.points[j][1] - a[1]) * ky, s = L ? Math.max(0, Math.min(1, (vx * ux + vy * uy) / L ** 2)) : 0, e = Math.hypot(vx - s * ux, vy - s * uy);
          let cle = j + '#0'; for (let n = 0; best.has(cle) && Math.abs(best.get(cle).d - cum[i - 1] - s * L) > 30; ) cle = j + '#' + ++n; // même cabine reprise plus loin = nouveau passage
          if (e <= seuil && !(best.get(cle)?.e <= e)) { const p = T.points[j]; best.set(cle, { j, e, d: cum[i - 1] + s * L, N: p[2], osm: p[3], ou: p[4], fixe: p[5], hx: ux / (L || 1), hy: uy / (L || 1) }); } }
      cum.push(cum[i - 1] + L);
    }
    const pay = (path.details.toll || []).filter(x => x[2] === 'all').map(([a, b]) => [cum[a], cum[b]]), pres = d => pay.some(([a, b]) => d > a - 1500 && d < b + 1500);
    const ok = x => x.N.length || x.ou != null || x.fixe != null, g = [];
    for (const x of [...best.values()].filter(x => pres(x.d)).sort((a, b) => a.d - b.d)) { const l = g[g.length - 1]; if (l && x.d - l.d < 700 && (x.osm === l.osm || !x.osm || !l.osm)) { const dt = l.dt || (ok(l) && ok(x) && (x.j === l.j || x.d - l.d > 150 || (x.hx * l.hx + x.hy * l.hy < .3 && x.d - l.d > 40))); if (!ok(l) && ok(x)) g[g.length - 1] = x; g[g.length - 1].dt = dt; } else g.push(x); }
    // A79 : portiques Ouest + Est franchis à la suite = tarif « transit », un seul = tarif de l'entrée ou sortie
    for (let i = 0; i < g.length; i++) { const m = /^(.*) (Ouest|Est)$/.exec(g[i].osm || ''), u = m && T.duo?.[m[1]]; if (!u) continue; const v = g[i + 1], w = v && v.osm.startsWith(m[1] + ' ') && v.osm !== g[i].osm; g[i] = { ...g[i], N: [], osm: w ? m[1] : g[i].osm, fixe: w ? u.T : u[m[2] === 'Ouest' ? 'O' : 'E'] }; if (w) g.splice(i + 1, 1); }
    // Gondreville (A19/A77) : prix différent selon que l'on vient de ou part vers le nord ou le sud de l'A77
    g.forEach((x, i) => { if (x.osm !== 'Gondreville') return; const sort = i && px(g[i - 1].N, x.N), but = x.d + (sort ? 5000 : -5000); let k = cum.findIndex(z => z >= but); if (k < 0) k = c.length - 1; const nord = c[k][1] > 48.0608; x.N = x.N.filter(n => /(\/N|NORD)$/.test(n) === nord); });
    const L = [], vu = new Map(); let tk = null; const seul = () => { if (tk) L.push({ t: tk.fixe != null ? 'fixe' : '?', n: tk.osm, eur: tk.fixe ?? undefined, d0: tk.d, d: tk.d }); tk = null; };
    g.forEach((x, i) => {
      if (x.ou != null) { seul(); const o = T.ouvrages[x.ou], e = (o.a86 && a86(date, x.hy < 0)) || (o.a355 && a355(date)) || saison(o, date); const av = vu.get(o.n), neuf = !av || x.d - av.d > 20000 || x.hx * av.hx + x.hy * av.hy < -.3; vu.set(o.n, neuf ? x : { ...av, d: x.d }); if (neuf) { L.push({ t: e != null ? 'ouvrage' : '?', n: o.n, eur: e ?? undefined, d0: x.d, d: x.d }); } return; }
      if (tk) { const r = px(tk.N, x.N); if (r) { L.push({ t: 'ticket', n: r.a.slice(4) + ' → ' + r.b.slice(4), eur: r.p, d0: tk.d, d: x.d }); tk = null; const nx = g[i + 1]; const cont = nx && pay.reduce((s, [a, b]) => s + Math.max(0, Math.min(b, nx.d) - Math.max(a, x.d)), 0) > .8 * (nx.d - x.d); if ((x.dt || cont) && nx && nx.fixe == null && (nx.dt || !(g[i + 2] && px(nx.N, g[i + 2].N))) && px(x.N, nx.N)) tk = x; return; } seul(); }
      const nx = g[i + 1]; if (x.N.length && nx && px(x.N, nx.N)) { tk = x; return; }
      if (x.fixe != null) L.push({ t: 'fixe', n: x.osm, eur: x.fixe, d0: x.d, d: x.d }); else L.push({ t: '?', n: x.osm || '(sans nom)', d0: x.d, d: x.d });
    }); seul();
    // mètres payants non expliqués : tarif au km de la route
    const refs = path.details.street_ref || [], parRef = i => { for (const [a, b, r] of refs) if (i >= a && i < b) { for (const q of String(r || '').split(/[;,]/)) { const t = T.km[q.replace(/\s+/g, '').toUpperCase()]; if (t) return t; } break; } return def; };
    let eurKm = 0, mKm = 0; for (const [i0, i1, v] of path.details.toll || []) if (v === 'all') for (let i = i0; i < i1; i++) { const m = (cum[i] + cum[i + 1]) / 2; let bd = 9e4, bt = '?'; for (const l of L) { const d = m >= l.d0 && m <= l.d ? -1 : Math.min(Math.abs(m - l.d0), Math.abs(m - l.d)); if (d < bd) { bd = d; bt = l.t; } } if (bt === '?') { const l = cum[i + 1] - cum[i]; mKm += l; eurKm += l / 1000 * parRef(i); } }
    const lib = (path.details.toll || []).some(([a, , v]) => v === 'all' && T.ouvrages.some(o => o.sensunique && Math.hypot((c[a][0] - o.z[1]) * 77, (c[a][1] - o.z[0]) * 111) < o.z[2]));
    if (!L.length || mKm < 1500 || (lib && mKm < 6000)) eurKm = 0;
    return { sur: L.reduce((s, l) => s + (l.eur || 0), 0), eurKm, mKm, lignes: L };
  };
}
