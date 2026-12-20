// Zones de vigilance (site et carte de la voiture) : portions d'un tracé qui traversent les disques de vigilance.json.
// vigilance.json (outils/vigilance_build.py) ne contient aucune position de radar : des disques au centre décalé au
// hasard, dont la traversée fait au moins 4 km sur autoroute, 2 km sur route, 500 m en ville. Comme les aides à la
// conduite autorisées, on signale une zone, jamais l'emplacement d'un appareil.
(function (global) {
  'use strict';
  const COL = '#f08c00';
  const MIN_LEN = 250, JOIN = 150;              // portion trop courte (le tracé frôle le bord) ; zones qui se touchent

  // R : { c: [[lon, lat]…], cum: [m…], n } (tracé de l'appli). Résultat trié : [{ d, len, v }] (m le long du tracé)
  function along(R, zones) {
    if (!R?.c || !zones?.length) return [];
    const cell = 20, key = (x, y) => x + ':' + y;                     // cases de 0,05° (≈ 5 km), rayon max 2,4 km
    let grid = along.grid;
    if (!grid || along.src !== zones) {
      grid = new Map();
      zones.forEach((z, i) => { const k = key(Math.floor(z.c[0] * cell), Math.floor(z.c[1] * cell)); (grid.get(k) || grid.set(k, []).get(k)).push(i); });
      along.grid = grid; along.src = zones;
    }
    const iv = [];
    const n = R.n || R.c.length;
    for (let i = 0; i < n - 1; i++) {
      const a = R.c[i], b = R.c[i + 1];
      const x0 = Math.floor(Math.min(a[0], b[0]) * cell) - 1, x1 = Math.floor(Math.max(a[0], b[0]) * cell) + 1;
      const y0 = Math.floor(Math.min(a[1], b[1]) * cell) - 1, y1 = Math.floor(Math.max(a[1], b[1]) * cell) + 1;
      if ((x1 - x0 + 1) * (y1 - y0 + 1) > 64) continue;               // segment aberrant (saut du tracé)
      const segL = R.cum[i + 1] - R.cum[i]; if (!(segL > 0)) continue;
      for (let x = x0; x <= x1; x++) for (let y = y0; y <= y1; y++) for (const zi of grid.get(key(x, y)) || []) {
        const z = zones[zi], kx = 111320 * Math.cos(z.c[1] * Math.PI / 180), ky = 110540;
        // segment dans le repère du centre (m) ; |p + t·u|² = r²
        const px = (a[0] - z.c[0]) * kx, py = (a[1] - z.c[1]) * ky, ux = (b[0] - a[0]) * kx, uy = (b[1] - a[1]) * ky;
        const A = ux * ux + uy * uy, B = 2 * (px * ux + py * uy), C = px * px + py * py - z.r * z.r;
        const D = B * B - 4 * A * C; if (D <= 0 || !A) continue;
        const sq = Math.sqrt(D), t0 = Math.max(0, (-B - sq) / (2 * A)), t1 = Math.min(1, (-B + sq) / (2 * A));
        if (t1 <= t0) continue;
        iv.push([R.cum[i] + t0 * segL, R.cum[i] + t1 * segL, z.v || 0]);
      }
    }
    iv.sort((p, q) => p[0] - q[0]);
    const out = [];
    for (const [d0, d1, v] of iv) {
      const last = out[out.length - 1];
      if (last && d0 <= last.e + JOIN) { last.e = Math.max(last.e, d1); if (v && (!last.v || v < last.v)) last.v = v; }
      else out.push({ d: d0, e: d1, v });
    }
    return out.filter(z => z.e - z.d >= MIN_LEN).map(z => ({ d: z.d, len: z.e - z.d, v: z.v || null }));
  }

  // coordonnées du tracé entre d0 et d1 (m)
  function slice(R, d0, d1) {
    const n = R.n || R.c.length, c = R.c, cum = R.cum, pt = (i, d) => {
      const L = cum[i + 1] - cum[i], t = L > 0 ? (d - cum[i]) / L : 0;
      return [c[i][0] + t * (c[i + 1][0] - c[i][0]), c[i][1] + t * (c[i + 1][1] - c[i][1])];
    };
    let i = 0; while (i < n - 2 && cum[i + 1] < d0) i++;
    const out = [pt(i, d0)];
    while (i < n - 2 && cum[i + 1] < d1) { i++; out.push(c[i]); }
    out.push(pt(i, Math.min(d1, cum[n - 1])));
    return out;
  }

  // pictogrammes (deux fois la taille affichée) : panneau de limitation avec pastille orange « ! » quand la vitesse
  // est connue (v), sinon rond orange « ! » à liseré blanc
  const LIMITES = [20, 30, 40, 50, 60, 70, 80, 90, 100, 110, 120, 130];
  function point(g, x, y, r, trait) {                      // « ! » blanc centré en (x, y), hauteur ≈ 2r
    g.fillStyle = '#ffffff';
    g.beginPath(); g.roundRect ? g.roundRect(x - trait / 2, y - r, trait, r * 1.25, trait / 2) : g.rect(x - trait / 2, y - r, trait, r * 1.25); g.fill();
    g.beginPath(); g.arc(x, y + r * .72, trait * .62, 0, 7); g.fill();
  }
  function icon(v) {
    const s = 64, cv = document.createElement('canvas'); cv.width = cv.height = s;
    const g = cv.getContext('2d');
    if (!v) {
      const c = s / 2;
      g.beginPath(); g.arc(c, c, 25, 0, 7); g.fillStyle = '#ffffff'; g.fill();
      g.beginPath(); g.arc(c, c, 21, 0, 7); g.fillStyle = COL; g.fill();
      point(g, c, c - 2, 12, 6.5);
      return g.getImageData(0, 0, s, s);
    }
    const cx = 29, cy = 35;
    g.beginPath(); g.arc(cx, cy, 26, 0, 7); g.fillStyle = '#ffffff'; g.fill();               // liseré blanc
    g.beginPath(); g.arc(cx, cy, 23, 0, 7); g.fillStyle = '#d62d20'; g.fill();
    g.beginPath(); g.arc(cx, cy, 16.5, 0, 7); g.fillStyle = '#ffffff'; g.fill();
    g.fillStyle = '#1c1c1c'; g.textAlign = 'center'; g.textBaseline = 'middle';
    g.font = `bold ${v >= 100 ? 15 : 19}px Inter, "Noto Sans", Arial, sans-serif`;
    g.fillText(String(v), cx, cy + 1);
    g.beginPath(); g.arc(50, 13, 11.5, 0, 7); g.fillStyle = '#ffffff'; g.fill();              // pastille orange « ! »
    g.beginPath(); g.arc(50, 13, 9, 0, 7); g.fillStyle = COL; g.fill();
    point(g, 50, 11.5, 5.5, 3.4);
    return g.getImageData(0, 0, s, s);
  }
  // 'vigil-0' (vitesse inconnue) et 'vigil-80'… ; une limitation hors liste prend le rond « ! »
  const nom = v => 'vigil-' + (LIMITES.includes(v) ? v : 0);
  function addImages(map) {
    for (const v of [0, ...LIMITES]) { const n = 'vigil-' + v; if (map.hasImage(n)) map.removeImage(n); map.addImage(n, icon(v), { pixelRatio: 2 }); }
  }

  global.LW2 = global.LW2 || {};
  global.LW2.vigilance = { COL, along, slice, icon, nom, addImages };
})(window);
