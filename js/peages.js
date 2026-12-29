/* Prix des péages d'un tracé (voiture, classe 1, sans badge) d'après peages.json (outils/peages/README.md).
 *   const calcul = LW2.peages.creer(grille), r = calcul(chemin, quand);
 *   chemin : réponse de GraphHopper (points non compressés, détails « toll » et « street_ref ») ;
 *   quand : Date, ou fonction (mètres depuis le départ) → Date, pour les tarifs selon l'heure ou la saison.
 *   r.sur : euros tirés des grilles ; r.eurKm : euros estimés au kilomètre sur les r.mKm mètres sans tarif ;
 *   r.lignes : { t: 'ticket' | 'fixe' | 'ouvrage' | '?', n: nom, eur, d0, d } (mètres depuis le départ) ;
 *   r.total : longueur du tracé (m) ;
 *   r.estimes : [mètre du début, mètre de la fin, euros] des morceaux estimés.
 * Même calcul dans l'appli Android (coeur/Peages.kt), comparé par android/outils/parite.mjs. */
(function (global) {
  const TARIF_KM = .105;                       // € par km d'une route sans tarif connu
  const SEUIL = 3;                             // m entre le tracé et la cabine ou le portique
  const RAD = Math.PI / 180;

  // jours fériés (Pâques : algorithme de Meeus) ; alsace : Vendredi saint et 26 décembre en plus
  function ferie(d, alsace) {
    const y = d.getFullYear(), a = y % 19, b = y / 100 | 0, c = y % 100;
    const h = (19 * a + b - (b >> 2) - ((b - ((b + 8) / 25 | 0) + 1) / 3 | 0) + 15) % 30, l = (32 + 2 * (b % 4) + 2 * (c >> 2) - h - c % 4) % 7;
    const m = (a + 11 * h + 22 * l) / 451 | 0, n = h + l - 7 * m + 114, paques = new Date(y, (n / 31 | 0) - 1, n % 31 + 1);
    const q = Math.round((new Date(y, d.getMonth(), d.getDate()) - paques) / 864e5), k = (d.getMonth() + 1) * 100 + d.getDate();
    return [1, 39, 50].includes(q) || [101, 501, 508, 714, 815, 1101, 1111, 1225].includes(k) || !!alsace && (q === -2 || k === 1226);
  }
  // prix d'un ouvrage à une date : heures creuses de l'A14 en semaine, périodes [« MM-JJ », « MM-JJ », prix], sinon prix de base
  function saison(o, d) {
    const h = d.getHours();
    if (o.creux && d.getDay() % 6 && !ferie(d) && ((h >= 10 && h < 16) || h >= 21 || h < 6)) return o.creux;
    const j = String(d.getMonth() + 1).padStart(2, '0') + '-' + String(d.getDate()).padStart(2, '0');
    for (const [u, v, p] of o.p || []) if (j >= u && j <= v) return p;
    return o.base;
  }
  // Duplex A86 : jour, heure et entrée (sans badge), reconnue à la latitude de la première gare franchie : Vélizy au sud
  // (colonne 9 : vers Rueil), Rueil au nord (5 : vers Vélizy), Vaucresson et l'A13 entre les deux (7 : vers Vélizy)
  const JOURS = ['Dimanches', 'Lundi', 'Mardi', 'Mercredi', 'Jeudi', 'Vendredi', 'Samedi'];
  const heure = (s) => { const m = /(\d+)H(\d*)/.exec(s); return +m[1] + (+m[2] || 0) / 60; };
  function a86(T, d, lat) {
    const j = JOURS[ferie(d) ? 0 : d.getDay()], h = d.getHours() + d.getMinutes() / 60;
    const l = T.a86.find((r) => r[0].startsWith(j) && r[1] === 'non' && h >= heure(r[2]) && h < heure(r[3]));
    return l && parseFloat(l[lat < 48.8 ? 9 : lat > 48.85 ? 5 : 7].replace(',', '.'));
  }
  // A355 : libellés officiels « du lundi au jeudi, de 09h00 à 15h29, les samedis de… »
  const JS = { lundi: 1, mardi: 2, mercredi: 3, jeudi: 4, vendredi: 5, samedi: 6, dimanche: 0 };
  function a355(T, d) {
    const j = ferie(d, true) ? 0 : d.getDay(), m = d.getHours() * 60 + d.getMinutes();
    for (const [texte, prix] of T.a355) {
      let js = null;
      for (const x of texte.toLowerCase().matchAll(/tous les jours|du lundi au (\w+?)(?=\s*de|,| )|les (vendredi|samedi|dimanche)s?|(?:et )?de\s*(\d+)h(\d+) à (\d+)h(\d+)/g)) {
        if (x[3] != null) { if (js?.includes(j) && m >= x[3] * 60 + +x[4] && m <= x[5] * 60 + +x[6]) return prix; }
        else js = x[0].startsWith('tous') ? [0, 1, 2, 3, 4, 5, 6] : x[1] ? [1, 2, 3, 4, 5, 6].filter((k) => k <= JS[x[1]]) : [JS[x[2]]];
      }
    }
  }

  function creer(T) {
    // points rangés par case de 0,01°
    const G = new Map(), cle = (x, y) => x + ',' + y;
    T.points.forEach((p, i) => { const k = cle(Math.floor(p[0] * 100), Math.floor(p[1] * 100)); G.has(k) ? G.get(k).push(i) : G.set(k, [i]); });
    const couple = (A, B) => {
      for (const a of A) for (const b of B) { const p = T.prix[a + '|' + b] ?? T.prix[b + '|' + a]; if (p != null) return { a, b, p }; }
      return null;
    };

    // cabines et portiques franchis, dans l'ordre du tracé ; la même cabine reprise plus loin (demi-tour) compte à nouveau
    function franchis(c, cum) {
      const best = new Map(), m = 1e-4;
      for (let i = 1; i < c.length; i++) {
        const a = c[i - 1], b = c[i], kx = Math.cos(a[1] * RAD) * 111320, ky = 111200;
        const ux = (b[0] - a[0]) * kx, uy = (b[1] - a[1]) * ky, L = Math.hypot(ux, uy);
        cum.push(cum[i - 1] + L);
        const x1 = Math.floor((Math.max(a[0], b[0]) + m) * 100), y1 = Math.floor((Math.max(a[1], b[1]) + m) * 100);
        for (let X = Math.floor((Math.min(a[0], b[0]) - m) * 100); X <= x1; X++) for (let Y = Math.floor((Math.min(a[1], b[1]) - m) * 100); Y <= y1; Y++) {
          for (const j of G.get(cle(X, Y)) || []) {
            const p = T.points[j], vx = (p[0] - a[0]) * kx, vy = (p[1] - a[1]) * ky;
            const s = L ? Math.max(0, Math.min(1, (vx * ux + vy * uy) / L ** 2)) : 0, e = Math.hypot(vx - s * ux, vy - s * uy);
            if (e > SEUIL) continue;
            const d = cum[i - 1] + s * L; let n = 0;
            while (best.has(j + '#' + n) && Math.abs(best.get(j + '#' + n).d - d) > 30) n++;
            const k = j + '#' + n;
            if (!(best.get(k)?.e <= e)) best.set(k, { j, e, d, N: p[2], osm: p[3], ou: p[4], fixe: p[5], hx: ux / (L || 1), hy: uy / (L || 1), dt: false });
          }
        }
      }
      return [...best.values()].sort((a, b) => a.d - b.d);
    }
    const connu = (x) => x.N.length > 0 || x.ou != null || x.fixe != null;
    // cabines voisines d'une même gare réunies ; dt : gare franchie deux fois (sortie puis nouvelle entrée)
    function gares(l) {
      const g = [];
      for (const x of l) {
        const p = g[g.length - 1];
        if (!p || x.d - p.d >= 700 || !(x.osm === p.osm || !x.osm || !p.osm)) { g.push(x); continue; }
        const dt = p.dt || (connu(p) && connu(x) && (x.j === p.j || x.d - p.d > 150 || (x.hx * p.hx + x.hy * p.hy < .3 && x.d - p.d > 40)));
        if (!connu(p) && connu(x)) g[g.length - 1] = x;
        g[g.length - 1].dt = dt;
      }
      // A79 : portiques Ouest + Est franchis à la suite = tarif « transit », un seul = tarif de l'entrée ou de la sortie
      for (let i = 0; i < g.length; i++) {
        const m = /^(.*) (Ouest|Est)$/.exec(g[i].osm || ''), u = m && T.duo[m[1]];
        if (!u) continue;
        const v = g[i + 1], w = !!v && v.osm.startsWith(m[1] + ' ') && v.osm !== g[i].osm;
        g[i] = { ...g[i], N: [], osm: w ? m[1] : g[i].osm, fixe: w ? u.T : u[m[2] === 'Ouest' ? 'O' : 'E'] };
        if (w) g.splice(i + 1, 1);
      }
      return g;
    }

    return function (path, quand = new Date()) {
      const a = typeof quand === 'function' ? quand : () => quand, c = path.points.coordinates, cum = [0];
      const segs = (path.details?.toll || []).filter((x) => x[2] === 'all'), touches = franchis(c, cum);
      const pay = segs.map(([i, j]) => [cum[i], cum[j]]), pres = (d) => pay.some(([x, y]) => d > x - 1500 && d < y + 1500);
      const g = gares(touches.filter((x) => pres(x.d)));
      // Gondreville (A19/A77) : prix différent selon que l'on vient de ou part vers le nord ou le sud de l'A77
      g.forEach((x, i) => {
        if (x.osm !== 'Gondreville') return;
        const but = x.d + (i && couple(g[i - 1].N, x.N) ? 5000 : -5000); let k = cum.findIndex((z) => z >= but);
        if (k < 0) k = c.length - 1;
        const nord = c[k][1] > 48.0608; x.N = x.N.filter((n) => /(\/N|NORD)$/.test(n) === nord);
      });

      const L = [], vus = new Map(); let tk = null;                       // tk : gare d'entrée en attente de sa sortie
      const ligne = (t, n, eur, d0, d) => L.push({ t: eur == null ? '?' : t, n: n || '(sans nom)', eur: eur ?? undefined, d0, d });
      const seule = () => { if (tk) ligne('fixe', tk.osm, tk.fixe, tk.d, tk.d); tk = null; };
      g.forEach((x, i) => {
        const nx = g[i + 1];
        if (x.ou != null) {
          seule();
          const o = T.ouvrages[x.ou], date = a(x.d), av = vus.get(o.n);
          const eur = (o.a86 && a86(T, date, T.points[x.j][1])) || (o.a355 && a355(T, date)) || saison(o, date);
          // plusieurs portiques du même ouvrage : un seul prix, sauf au retour ou bien plus loin
          const neuf = !av || x.d - av.d > 20000 || x.hx * av.hx + x.hy * av.hy < -.3;
          vus.set(o.n, neuf ? x : { ...av, d: x.d });
          if (neuf) ligne('ouvrage', o.n, eur, x.d, x.d);
          return;
        }
        if (tk) {
          const r = couple(tk.N, x.N);
          if (r) {
            ligne('ticket', r.a.slice(r.a.indexOf(':') + 1) + ' → ' + r.b.slice(r.b.indexOf(':') + 1), r.p, tk.d, x.d); tk = null;
            // la sortie est aussi une entrée : demi-tour à la gare, ou autoroute payante sans interruption jusqu'à la suivante
            const suite = nx && pay.reduce((s, [u, v]) => s + Math.max(0, Math.min(v, nx.d) - Math.max(u, x.d)), 0) > .8 * (nx.d - x.d);
            if ((x.dt || suite) && nx && nx.fixe == null && (nx.dt || !(g[i + 2] && couple(nx.N, g[i + 2].N))) && couple(x.N, nx.N)) tk = x;
            return;
          }
          seule();
        }
        if (x.N.length && nx && couple(x.N, nx.N)) { tk = x; return; }
        ligne('fixe', x.osm, x.fixe, x.d, x.d);
      });
      seule();

      // morceaux payants proches d'une gare sans prix : tarif au km de la route
      const refs = path.details?.street_ref || [];
      const parKm = (i) => {
        for (const [u, v, r] of refs) if (i >= u && i < v) { for (const q of String(r || '').split(/[;,]/)) { const t = T.km[q.replace(/\s+/g, '').toUpperCase()]; if (t) return t; } break; }
        return TARIF_KM;
      };
      let eurKm = 0, mKm = 0, estimes = [];
      if (L.some((l) => l.t === '?')) for (const [i0, i1] of segs) for (let i = i0; i < i1; i++) {
        const m = (cum[i] + cum[i + 1]) / 2; let bd = 9e4, bt = '?';
        for (const l of L) { const d = m >= l.d0 && m <= l.d ? -1 : Math.min(Math.abs(m - l.d0), Math.abs(m - l.d)); if (d < bd) { bd = d; bt = l.t; } }
        if (bt !== '?') continue;
        const q = cum[i + 1] - cum[i], eur = q / 1000 * parKm(i), e = estimes[estimes.length - 1];
        mKm += q; eurKm += eur;
        if (e && e[1] === cum[i]) { e[1] = cum[i + 1]; e[2] += eur; } else estimes.push([cum[i], cum[i + 1], eur]);
      }
      // ouvrage gratuit au retour (île de Ré) : pas d'estimation
      const libre = segs.some(([i]) => T.ouvrages.some((o) => o.sensunique && Math.hypot((c[i][0] - o.z[1]) * 77, (c[i][1] - o.z[0]) * 111) < o.z[2]));
      if (mKm < 1500 || (libre && mKm < 6000)) { eurKm = 0; estimes = []; }
      return { total: cum[cum.length - 1], sur: L.reduce((s, l) => s + (l.eur || 0), 0), eurKm, mKm, lignes: L, estimes };
    };
  }

  (global.LW2 = global.LW2 || {}).peages = { creer, TARIF_KM };
})(globalThis);
