/* ============================================================================
   partage.js : partage d'un trajet, sans serveur : lien « #trajet=LT1.xxxx » et fichier GPX

   Le lien contient le titre, les points, les recharges, le profil de calcul et la forme simplifiée du tracé (à 60 m
   près, 200 m au plus pour un très long trajet). À l'ouverture, le trajet est recalculé avec ce profil, puis comparé à cette forme. Avant l'envoi, l'appli
   vérifie que ce calcul redonne la même route ; sinon (trajet modifié, carte mise à jour depuis…) le lien contient le
   tracé lui-même (« trace », format des trajets enregistrés), simplifié à 1 m : il est nettement plus long.
   Un lien vient de n'importe qui : lire() vérifie les nombres et nettoie tous les textes.
   API : window.LWPartageTrajet = { reduire, indices, meme, lien, lire, gpx }.
   ============================================================================ */
(() => {
  const PREFIXE = 'LT1.', PROFILS = ['car', 'car_equilibre', 'car_court', 'car_sans_peage'], KY = 111200;
  const kx = c => 111320 * Math.cos(c[0][1] * Math.PI / 180);
  // distance (m) du point p au segment [a, b]
  function ecart(p, a, b, KX) {
    const ux = (b[0] - a[0]) * KX, uy = (b[1] - a[1]) * KY, vx = (p[0] - a[0]) * KX, vy = (p[1] - a[1]) * KY;
    const s = Math.max(0, Math.min(1, (vx * ux + vy * uy) / (ux * ux + uy * uy || 1)));
    return Math.hypot(vx - s * ux, vy - s * uy);
  }
  /** Indices des points à garder (Douglas-Peucker) : aucun point retiré n'est à plus de `tol` mètres ; `fixes` : toujours gardés. */
  function indices(c, tol, fixes = []) {
    const F = [...new Set([0, c.length - 1, ...fixes])].filter(i => i >= 0 && i < c.length).sort((a, b) => a - b), G = new Set(F), pile = [], KX = kx(c);
    for (let i = 1; i < F.length; i++) pile.push([F[i - 1], F[i]]);
    while (pile.length) {
      const [a, b] = pile.pop(); let m = tol, j = -1;
      for (let i = a + 1; i < b; i++) { const d = ecart(c[i], c[a], c[b], KX); if (d > m) { m = d; j = i; } }
      if (j > 0) { G.add(j); pile.push([a, j], [j, b]); }
    }
    return [...G].sort((a, b) => a - b);
  }
  /** Tracé allégé : points retirés à `tol` mètres près, consignes et portions (péages, vitesses…) renumérotées. */
  function reduire(path, tol, fixes = []) {
    const c = path.points.coordinates, ins = path.instructions || [], det = path.details || {}, f = [...fixes];
    ins.forEach(x => f.push(...x.interval)); Object.values(det).forEach(l => l.forEach(x => f.push(x[0], x[1])));
    const g = indices(c, tol, f), rang = new Map(g.map((i, k) => [i, k]));
    return { ...path, points: { coordinates: g.map(i => c[i].length > 2 ? [c[i][0], c[i][1], Math.round(c[i][2])] : c[i]) },
      instructions: ins.map(x => ({ ...x, interval: x.interval.map(i => rang.get(i)) })),
      details: Object.fromEntries(Object.entries(det).map(([k, l]) => [k, l.map(([a, b, v]) => [rang.get(a), rang.get(b), v])])) };
  }
  // tous les points de a, dans l'ordre, à moins de `tol` mètres de b
  function suit(a, b, tol) {
    const KX = kx(a); let j = 1;
    for (const p of a) {
      let k = j; while (k < b.length && ecart(p, b[k - 1], b[k], KX) > tol) k++;
      if (k >= b.length) return false;
      j = Math.max(1, k - 3);                 // un point peut revenir un peu en arrière dans un virage serré
    }
    return true;
  }
  /** Même route, à `tol` mètres près. */
  const meme = (a, b, tol) => a.length > 1 && b.length > 1 && suit(a, b, tol) && suit(b, a, tol);

  const lien = async o => location.origin + location.pathname + '#trajet=' + await window.LWTransfert.coder(PREFIXE, o);

  // textes venus d'un lien : sans caractère qui permettrait d'écrire du HTML
  const nettoyer = (x, max = 160) => typeof x === 'string' ? x.replace(/[<>"`]/g, '').replace(/'/g, '’').slice(0, max)
    : Array.isArray(x) ? x.map(y => nettoyer(y, max)) : x && typeof x === 'object' ? Object.fromEntries(Object.entries(x).map(([k, v]) => [k, nettoyer(v, max)])) : x;
  const nb = (x, min, max) => typeof x === 'number' && x >= min && x <= max;
  const faux = () => { throw new Error('trajet incomplet'); };
  function lireTrace(t) {
    if (!t || typeof t.points !== 'string' || !/^[?-~]+$/.test(t.points) || !nb(t.time, 0, 1e10) || !nb(t.distance, 0, 1e8)) faux();
    const ins = Array.isArray(t.instructions) ? t.instructions : [], det = t.details || {}, w = t.snapped_waypoints || [];
    const iv = (a, b) => Number.isInteger(a) && Number.isInteger(b) && a >= 0 && b >= a;
    if (!ins.every(x => x && nb(x.sign, -99, 99) && Array.isArray(x.interval) && iv(...x.interval) && nb(x.distance, 0, 1e8) && nb(x.time, 0, 1e10))) faux();
    if (!Array.isArray(w) || !w.every(p => nb(p?.[0], -180, 180) && nb(p?.[1], -90, 90))) faux();
    const details = {};
    for (const k of ['street_ref', 'toll', 'max_speed', 'roundabout']) if (det[k]) { if (!Array.isArray(det[k]) || !det[k].every(x => Array.isArray(x) && iv(x[0], x[1]))) faux(); details[k] = nettoyer(det[k]); }
    return { v: 1, ...(PROFILS.includes(t.profil) ? { profil: t.profil } : {}), time: t.time, distance: t.distance, points: t.points,
      ...(typeof t.ele === 'string' && /^[?-~]+$/.test(t.ele) ? { ele: t.ele } : {}), instructions: nettoyer(ins, 300), details, snapped_waypoints: w };
  }
  /** Lit un lien ou un code collé : { titre, pts, ch, profil, forme + tol | trace }, vérifié ; lève une erreur sinon. */
  async function lire(texte) {
    const o = await window.LWTransfert.decoder(PREFIXE, texte, '#trajet=');
    if (!o || o.v !== 1 || !Array.isArray(o.pts) || o.pts.length < 2 || o.pts.length > 60) faux();
    const pts = o.pts.map(p => {
      if (!nb(p?.lon, -180, 180) || !nb(p.lat, -90, 90)) faux();
      const via = p.via === true;
      return { name: nettoyer(String(p.name || (via ? '' : 'Étape'))), label: nettoyer(String(p.label || '')), lon: p.lon, lat: p.lat,
        ...(via ? { via } : {}), ...(['stop', 'pass'].includes(p.kind) ? { kind: p.kind } : {}), ...(nb(p.stay, 0, 1e6) ? { stay: p.stay } : {}) };
    });
    const ch = (Array.isArray(o.ch) ? o.ch : []).slice(0, 40).filter(x => nb(x?.[0], -180, 180) && nb(x[1], -90, 90)).map(x => [x[0], x[1], nb(x[2], 1, 100) ? x[2] : 80]);
    return { titre: nettoyer(String(o.titre || ''), 80), pts, ch, profil: PROFILS.includes(o.profil) ? o.profil : 'car',
      ...(o.trace ? { trace: lireTrace(o.trace) } : { tol: nb(o.tol, 10, 1000) ? o.tol : 60, forme: typeof o.forme === 'string' && /^[?-~]+$/.test(o.forme) ? o.forme : '' }) };
  }

  const xml = s => String(s ?? '').replace(/[\u0000-\u0008\u000b\u000c\u000e-\u001f]/g, '').replace(/[&<>"]/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;' })[c]);
  /** Fichier GPX 1.1 : étapes et recharges (wpt), puis le tracé complet avec ses altitudes (trk). lieux : [{ nom, desc, lon, lat }]. */
  function gpx(titre, lieux, coords) {
    const n = x => (+x).toFixed(6);
    return `<?xml version="1.0" encoding="UTF-8"?>
<gpx version="1.1" creator="LaWatture" xmlns="http://www.topografix.com/GPX/1/1">
<metadata><name>${xml(titre)}</name></metadata>
${lieux.map(p => `<wpt lat="${n(p.lat)}" lon="${n(p.lon)}"><name>${xml(p.nom)}</name>${p.desc ? `<desc>${xml(p.desc)}</desc>` : ''}</wpt>`).join('\n')}
<trk><name>${xml(titre)}</name><trkseg>
${coords.map(c => `<trkpt lat="${n(c[1])}" lon="${n(c[0])}">${Number.isFinite(c[2]) ? `<ele>${c[2].toFixed(1)}</ele>` : ''}</trkpt>`).join('\n')}
</trkseg></trk>
</gpx>
`;
  }
  window.LWPartageTrajet = { reduire, indices, meme, lien, lire, gpx };
})();
