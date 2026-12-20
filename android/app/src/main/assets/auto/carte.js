/* ============================================================================
   carte.js : la carte seule, sans interface, dessinée sur les écrans de la voiture.

   Deux exemplaires tournent : « central » (grand écran) et « combine » (derrière le volant).
   Les bandeaux, boutons et listes sont dessinés par Android Auto, jamais ici. Sur le combiné,
   Google n'autorise que la carte et le tracé : pas de bulle de vitesse.

   L'application Android pousse l'état avec evaluateJavascript (window.LW.…) ; la page ne décide de rien.
   Le mouvement de la flèche et de la caméra vient de js/guidage.js (Session.display), comme sur le site.
   ========================================================================== */
(() => {
  'use strict';
  const GD = window.LW2.guidage, TF = window.LW2.trafic, VG = window.LW2.vigilance, $ = s => document.querySelector(s);
  const ROLE = new URLSearchParams(location.search).get('role') === 'combine' ? 'combine' : 'central';
  const combine = ROLE === 'combine';
  GD.voice.mode = 'muet';                        // les annonces sont dites par l'application
  document.body.classList.add(ROLE);

  const FC = f => ({ type: 'FeatureCollection', features: f });
  const ligne = (c, p = {}) => ({ type: 'Feature', properties: p, geometry: { type: 'LineString', coordinates: c } });
  const VOITURE = '<svg viewBox="0 0 48 48"><circle cx="24" cy="24" r="21" fill="#fff"/><circle cx="24" cy="24" r="17.5" fill="#1a73e8"/><path d="M24 11.5 33 34l-9-5-9 5z" fill="#fff"/></svg>';
  const bulle = (fond, dessin) => `<svg viewBox="0 0 30 38"><path d="M15 37C9 29 2 23 2 14.5a13 13 0 0 1 26 0C28 23 21 29 15 37z" fill="${fond}"/>${dessin}</svg>`;
  const REPERE = {
    fin: bulle('#fff', '<path d="M10.5 22V8M10.5 8.5h10l-2 3.5 2 3.5h-10" fill="none" stroke="#1b1c1c" stroke-width="2" stroke-linejoin="round" stroke-linecap="round"/>'),
    etape: bulle('#fff', '<circle cx="15" cy="14.5" r="4.5" fill="#1b1c1c"/>'),
    recharge: bulle('#1f9d55', '<path d="M16.5 6.5 9.5 16h5l-1 6.5L20.5 13h-5z" fill="#fff"/>'),
  };

  let nuit = combine, fond = '', zone = { left: 0, top: 0, right: 0, bottom: 0 };
  let trafic = [], travaux = false;                  // info trafic (écran central), envoyée par l'application
  let zonesVigil = null, vigilR = null, vigilL = [];  // zones de vigilance (vigilance.json), envoyées par l'application
  let S = null, trait = null, variantes = null, bornes = [], semis = [], moi = null, durees = [];
  let orient = '3d';                                  // suivi : '3d' cap en haut, '2d' nord en haut (boussole)
  let vue = 'suivi', zoomPlus = 0, libre = 0, zoomSuivi = 16, dernier = 0, image = 0, reperes = [], pret = false;

  // combiné : toujours le style de nuit, comme le demande Google pour les cartes derrière le volant
  const estNuit = () => combine || nuit;
  const style = () => !combine && fond === 'liberty' ? 'https://tiles.openfreemap.org/styles/liberty' : `../styles/${estNuit() ? 'night' : 'day'}${fond === 'liberty' ? '' : fond}.json`;
  let styleCourant = style();
  document.body.classList.toggle('nuit', estNuit());
  const map = new maplibregl.Map({ container: 'carte', style: styleCourant, center: [2.4, 46.6], zoom: 5, attributionControl: false,
    interactive: false, fadeDuration: 0, pixelRatio: Math.min(devicePixelRatio, combine ? 1.5 : 2), maxPitch: 60 });
  const couleurs = () => estNuit() ? { line: '#5f9dff', casing: '#1d2c40', alt: '#4d6f9e' } : { line: '#1f6fe5', casing: '#ffffff', alt: '#9cc0f0' };

  /* --- calques du tracé (mêmes largeurs et couleurs que le site) --- */
  map.on('style.load', () => {
    pret = true;
    // tracé sous les noms et numéros de routes, qui restent lisibles au volant
    const noms = map.getStyle().layers.find(l => l.type === 'symbol')?.id;
    const C = couleurs(), w = (a, b) => ['interpolate', ['linear'], ['zoom'], 5, a, 13, b];
    const pose = (id, source, filter, paint, cap = 'round') => map.addLayer({ id, source, type: 'line', ...(filter ? { filter } : {}), paint, layout: { 'line-join': 'round', 'line-cap': cap } }, noms);
    map.addSource('variantes', { type: 'geojson', data: FC([]) });
    map.addSource('trace', { type: 'geojson', data: FC([]), lineMetrics: true });
    map.addSource('semis', { type: 'geojson', data: FC([]) });
    map.addSource('bornes', { type: 'geojson', data: FC([]) });
    pose('var-b', 'variantes', null, { 'line-color': C.casing, 'line-width': ['interpolate', ['linear'], ['zoom'], 5, 5, 13, 8] });
    pose('var', 'variantes', null, { 'line-color': ['case', ['==', ['get', 'choisi'], 1], C.line, C.alt], 'line-width': ['case', ['==', ['get', 'choisi'], 1], 5.5, 4.5] });
    const coupe = c => ({ 'line-gradient': ['step', ['line-progress'], 'rgba(0,0,0,0)', 0, c] });
    pose('devant-b', 'trace', ['>', ['get', 'i'], 1e9], { 'line-color': C.casing, 'line-width': w(7.5, 11.5) });
    pose('cours-b', 'trace', ['==', ['get', 'i'], -1], { ...coupe(C.casing), 'line-width': w(7.5, 11.5) }, 'butt');
    pose('devant', 'trace', ['>', ['get', 'i'], 1e9], { 'line-color': C.line, 'line-width': w(4.5, 8) });
    pose('cours', 'trace', ['==', ['get', 'i'], -1], { ...coupe(C.line), 'line-width': w(4.5, 8) }, 'butt');
    const etat = ['match', ['get', 'e'], 'free', '#45b449', 'busy', '#e5484d', estNuit() ? '#7b8485' : '#9aa3a5'];
    // bornes du fond de carte : plus petites que celles d'une liste, libres dessinées par-dessus les autres
    map.addLayer({ id: 'semis', type: 'circle', source: 'semis', layout: { 'circle-sort-key': ['match', ['get', 'e'], 'free', 2, 'busy', 1, 0] }, paint: {
      'circle-radius': ['interpolate', ['linear'], ['zoom'], 6, 2.5, 10, 4, 15, 8], 'circle-stroke-width': 1.5, 'circle-stroke-color': estNuit() ? '#1d2c40' : '#ffffff', 'circle-color': etat } });
    map.addLayer({ id: 'bornes', type: 'circle', source: 'bornes', paint: {
      'circle-radius': ['interpolate', ['linear'], ['zoom'], 6, 4, 13, 8], 'circle-stroke-width': 1.5, 'circle-stroke-color': estNuit() ? '#1d2c40' : '#ffffff',
      'circle-color': etat } });
    if (!combine) { calquesTrafic(); calquesVigil(); }
    if (trait) trait.cur = -1;
    donnees();
  });

  /* --- info trafic (écran central) : mêmes panneaux et mêmes règles que le site (js/trafic.js, js/app.js) --- */
  // « en cours » toujours ; « durable » seulement si travaux ; sur le trajet (on = 1) toujours, agrandi, le reste atténué ;
  // fermetures longues grisées dès le zoom 9 ; sous le zoom 8, bouchons, accidents et fermetures en cours seulement.
  // La ligne de l'événement passe sur le tracé, sous les noms de routes.
  function filtreTrafic(geom) {
    const live = ['==', ['get', 'lv'], 1], onRt = ['==', ['get', 'on'], 1];
    const shown = ['any', live, onRt, travaux, ['all', ['==', ['get', 'k'], 'fermeture'], ['>=', ['zoom'], 9]]];
    const far = ['any', onRt, ['>=', ['zoom'], 8], ['all', live, ['in', ['get', 'k'], ['literal', ['bouchon', 'accident', 'fermeture']]]]];
    return ['all', ['==', ['geometry-type'], geom], shown, far];
  }
  function calquesTrafic() {
    TF.addImages(map);
    const noms = map.getStyle().layers.find(l => l.type === 'symbol')?.id, w = (a, b) => ['interpolate', ['linear'], ['zoom'], 7, a, 14, b];
    const couleur = ['match', ['get', 'k'], ...Object.entries(TF.COL).flat(), '#7d8487'], hors = v => ['case', ['==', ['get', 'on'], 0], v, 1];
    map.addSource('trafic', { type: 'geojson', data: FC([]) });
    map.addLayer({ id: 'trafic-b', type: 'line', source: 'trafic', minzoom: 7, filter: filtreTrafic('LineString'), layout: { 'line-cap': 'round', 'line-join': 'round' },
      paint: { 'line-color': estNuit() ? '#1d2c40' : '#ffffff', 'line-width': w(4, 9), 'line-opacity': ['*', hors(.35), .85] } }, noms);
    map.addLayer({ id: 'trafic-l', type: 'line', source: 'trafic', minzoom: 7, filter: filtreTrafic('LineString'), layout: { 'line-cap': 'round', 'line-join': 'round' },
      paint: { 'line-color': couleur, 'line-width': w(2.4, 5.5), 'line-opacity': ['*', hors(.35), ['case', ['==', ['get', 'lv'], 1], .95, .6]],
        'line-dasharray': ['case', ['==', ['get', 'k'], 'fermeture'], ['literal', [1.2, 1]], ['literal', [1, 0]]] } }, noms);
    map.addLayer({ id: 'trafic-p', type: 'symbol', source: 'trafic', filter: filtreTrafic('Point'),
      layout: { 'icon-image': ['get', 'img'], 'icon-anchor': 'bottom', 'icon-offset': [0, -2], 'icon-allow-overlap': true, 'symbol-sort-key': ['get', 'rk'],
        'icon-size': ['interpolate', ['linear'], ['zoom'],
          5, ['*', ['case', ['==', ['get', 'on'], 1], 1.3, 1], ['case', ['==', ['get', 'lv'], 1], .8, .65]],
          12, ['*', ['case', ['==', ['get', 'on'], 1], 1.3, 1], ['case', ['==', ['get', 'lv'], 1], 1.1, .9]]] },
      paint: { 'icon-opacity': hors(.4) } });
  }
  function donneesTrafic() {
    if (!pret || combine || !map.getSource('trafic')) return;
    const f = [];
    for (const x of trafic) {
      const p = TF.prep(x.properties), c = x.geometry.coordinates;
      f.push({ type: 'Feature', geometry: x.geometry, properties: p });
      if (x.geometry.type === 'LineString') f.push({ type: 'Feature', geometry: { type: 'Point', coordinates: TF.midAlong(c) }, properties: p });
    }
    map.getSource('trafic').setData(FC(f));
    for (const [id, g] of [['trafic-b', 'LineString'], ['trafic-l', 'LineString'], ['trafic-p', 'Point']]) map.setFilter(id, filtreTrafic(g));
  }
  /* --- zones de vigilance (écran central) : pictogramme au début de chaque zone du tracé (js/vigilance.js) --- */
  function calquesVigil() {
    VG.addImages(map);
    map.addSource('vigil', { type: 'geojson', data: FC([]) });
    map.addLayer({ id: 'vigil-p', type: 'symbol', source: 'vigil', minzoom: 8, filter: ['==', ['geometry-type'], 'Point'],
      layout: { 'icon-image': ['get', 'img'], 'icon-size': ['interpolate', ['linear'], ['zoom'], 8, .75, 13, 1.05], 'icon-anchor': 'bottom', 'icon-allow-overlap': true } });
  }
  // tracé suivi, sinon variante choisie (distances cumulées calculées ici)
  function traceVigil() {
    if (S) return S.R;
    const v = variantes?.find(x => x.choisi) || variantes?.[0]; if (!v) return null;
    if (v.R) return v.R;
    const c = v.c, cum = [0];
    for (let i = 1; i < c.length; i++) { const k = Math.cos(c[i][1] * Math.PI / 180); cum.push(cum[i - 1] + Math.hypot((c[i][0] - c[i - 1][0]) * 111320 * k, (c[i][1] - c[i - 1][1]) * 110540)); }
    return (v.R = { c, cum, n: c.length });
  }
  function donneesVigil() {
    if (!pret || combine || !map.getSource('vigil')) return;
    const R = zonesVigil ? traceVigil() : null;
    if (R !== vigilR) { vigilR = R; vigilL = R ? VG.along(R, zonesVigil) : []; }
    const f = [];
    for (const z of vigilL) {
      f.push({ type: 'Feature', geometry: { type: 'Point', coordinates: VG.slice(R, z.d, z.d + 1)[0] }, properties: { img: VG.nom(z.v) } });   // pictogramme seul
    }
    map.getSource('vigil').setData(FC(f));
  }
  let imageVigil = null;
  // sous la pastille de l'info trafic quand elle est affichée
  function placerVigil() { $('#vigil').style.top = zone.top + 16 + ($('#alerte').classList.contains('on') ? 56 : 0) + 'px'; }
  // pastille du prochain événement, dans le coin haut gauche de la zone libre ; panneau dessiné par js/trafic.js
  const imagesTrafic = {};
  function imageTrafic(k) {
    if (!imagesTrafic[k]) { const d = TF.icon(k), c = document.createElement('canvas'); c.width = d.width; c.height = d.height; c.getContext('2d').putImageData(d, 0, 0); imagesTrafic[k] = c.toDataURL(); }
    return imagesTrafic[k];
  }
  // contexte graphique repris par le système : on reconstruit le style
  map.on('webglcontextrestored', () => { pret = false; map.setStyle(styleCourant, { diff: false }); });

  function donnees() {
    if (!pret) return;
    map.getSource('variantes').setData(FC(!S && variantes ? variantes.map(v => ligne(v.c, { choisi: v.choisi ? 1 : 0 })).sort((a, b) => a.properties.choisi - b.properties.choisi) : []));
    map.getSource('trace').setData(S && trait ? FC(trait.blocs.map(b => ligne(S.R.c.slice(b.a, b.b + 1), { i: b.i }))) : FC([]));
    const points = l => FC(combine ? [] : l.map(b => ({ type: 'Feature', properties: { e: b.e }, geometry: { type: 'Point', coordinates: [b.lon, b.lat] } })));
    map.getSource('bornes').setData(points(bornes)); map.getSource('semis').setData(points(semis));
    if (!S) for (const id of ['devant', 'devant-b', 'cours', 'cours-b']) map.setFilter(id, ['==', ['get', 'i'], -1]);
    donneesTrafic(); donneesVigil();
  }
  const marque = (html, ll, cls, ancre) => { const el = document.createElement('div'); el.className = cls; el.innerHTML = html;
    return new maplibregl.Marker({ element: el, anchor: ancre, subpixelPositioning: true }).setLngLat(ll).addTo(map); };
  let voiture = null;
  function placerVoiture(ll, cap) {
    if (!voiture) { voiture = marque(VOITURE, ll, 'voiture', 'center'); voiture.setRotationAlignment('map'); voiture.setPitchAlignment('map'); }
    voiture.setLngLat(ll).setRotation(cap || 0);
  }
  function placerReperes(arrets) {
    reperes.forEach(m => m.remove());
    reperes = arrets.map(a => marque(a.final ? REPERE.fin : a.recharge ? REPERE.recharge : REPERE.etape, [a.lon, a.lat], 'repere', 'bottom'));
  }

  // durée de chaque variante en bulle sur son tracé (choisie au milieu, les autres plus loin pour ne pas se chevaucher)
  function placerDurees() {
    durees.forEach(m => m.remove()); durees = [];
    if (combine || !variantes || S) return;
    variantes.forEach((v, i) => {
      if (!v.c || v.c.length < 2 || !(v.min > 0)) return;
      const f = v.choisi ? .5 : .62 + .08 * (i % 3), c = v.c, d = [0];
      for (let k = 1; k < c.length; k++) d.push(d[k - 1] + Math.hypot(c[k][0] - c[k - 1][0], c[k][1] - c[k - 1][1]));
      const h = d[d.length - 1] * f; let k = 1; while (k < c.length - 1 && d[k] < h) k++;
      const t = d[k] > d[k - 1] ? (h - d[k - 1]) / (d[k] - d[k - 1]) : 0, p = [c[k - 1][0] + t * (c[k][0] - c[k - 1][0]), c[k - 1][1] + t * (c[k][1] - c[k - 1][1])];
      const txt = v.min >= 60 ? `${Math.floor(v.min / 60)} h ${String(v.min % 60).padStart(2, '0')}` : `${v.min} min`;
      durees.push(marque(`<span>${txt}</span>`, p, 'duree' + (v.choisi ? ' choisie' : ''), 'center'));
    });
  }

  /* --- tracé effacé derrière la flèche : tronçons de 10 km, coupés par un dégradé --- */
  function preparerTrait(R) {
    const n = R.c.length, merc = new Float64Array(n), blocs = [];
    const q = p => { const s = Math.sin(p[1] * Math.PI / 180); return [(p[0] + 180) / 360, .5 - Math.log((1 + s) / (1 - s)) / (4 * Math.PI)]; };
    let [px, py] = q(R.c[0]);
    for (let i = 1; i < n; i++) { const [x, y] = q(R.c[i]); merc[i] = merc[i - 1] + Math.hypot(x - px, y - py); px = x; py = y; }
    for (let a = 0; a < n - 1;) { let b = a + 1; while (b < n - 1 && R.cum[b] - R.cum[a] < 10000) b++; blocs.push({ i: blocs.length, a, b, d0: R.cum[a] }); a = b; }
    return { merc, blocs, cur: -1, s: -1, max: 0 };
  }
  function effacer(d) {
    if (!pret || !S || !trait) return;
    const T = trait, R = S.R; T.max = Math.max(T.max, d);
    let k = T.blocs.length - 1; while (k > 0 && T.blocs[k].d0 > T.max) k--;
    if (k !== T.cur) {
      for (const id of ['devant', 'devant-b']) map.setFilter(id, ['>', ['get', 'i'], k]);
      for (const id of ['cours', 'cours-b']) map.setFilter(id, ['==', ['get', 'i'], k]);
      T.cur = k; T.s = -1;
    }
    const mpp = 156543.03 * Math.cos(R.c[0][1] * Math.PI / 180) / 2 ** map.getZoom();
    if (T.s >= 0 && Math.abs(T.max - T.s) < Math.max(.5, 1.5 * mpp)) return;
    T.s = T.max;
    const P = GD.pointAt(R, T.max), i = Math.min(P.i, R.n - 2), L = R.cum[i + 1] - R.cum[i], t = L ? (T.max - R.cum[i]) / L : 0, b = T.blocs[k];
    const m = T.merc[i] + (T.merc[i + 1] - T.merc[i]) * t, m0 = T.merc[b.a], m1 = T.merc[b.b], f = m1 > m0 ? Math.max(0, Math.min(1, (m - m0) / (m1 - m0))) : 0, C = couleurs();
    map.setPaintProperty('cours', 'line-gradient', ['step', ['line-progress'], 'rgba(0,0,0,0)', f, C.line]);
    map.setPaintProperty('cours-b', 'line-gradient', ['step', ['line-progress'], 'rgba(0,0,0,0)', f, C.casing]);
  }

  /* --- caméra --- */
  // zone libre (hors bandeaux d'Android Auto) : la voiture y est placée aux 3/4 de la hauteur
  function marges() {
    const H = innerHeight, h = Math.max(60, H - zone.top - zone.bottom);
    return { left: zone.left, right: zone.right, bottom: zone.bottom, top: Math.min(H - zone.bottom - 50, zone.top + h * (combine ? .4 : .46)) };
  }
  function cadrer(points, duree = 500) {
    if (points.length < 1) return;
    const b = points.reduce((a, p) => a.extend(p), new maplibregl.LngLatBounds(points[0], points[0]));
    const m = { left: zone.left + 36, right: zone.right + 36, top: zone.top + 48, bottom: zone.bottom + 28 };
    // écran très bas : les marges ne doivent pas dépasser la place disponible
    if (m.left + m.right > innerWidth - 60) m.left = m.right = 20;
    if (m.top + m.bottom > innerHeight - 60) m.top = m.bottom = 12;
    map.setPadding({ left: 0, right: 0, top: 0, bottom: 0 });
    map.fitBounds(b, { padding: m, bearing: 0, pitch: 0, duration: duree, maxZoom: 16 });
  }
  function recadrer() {
    if (S) { if (vue === 'trajet') cadrer(S.R.c.slice(GD.segAt(S.R, S.sFix))); else if (vue === 'suivi') map.setPadding(marges()); return; }
    if (variantes) return cadrer(variantes.flatMap(v => v.c));
    if (bornes.length) return cadrer([...bornes.map(b => [b.lon, b.lat]), ...(moi ? [[moi.lon, moi.lat]] : [])]);
    if (moi) { map.setPadding({ ...zone }); map.easeTo({ center: [moi.lon, moi.lat], zoom: 14 + zoomPlus, bearing: 0, pitch: 0, duration: 500 }); }
  }
  const INTERVALLE = combine ? 1000 / 20 : 1000 / 30;     // deux cartes tournent ensemble : on ménage le téléphone
  function boucle(t) {
    image = requestAnimationFrame(boucle);
    if (!S || t - dernier < INTERVALLE - 4) return;
    const dt = Math.min(.1, (t - dernier) / 1000); dernier = t;
    const D = S.display(dt);
    placerVoiture(D.ll, D.brg);
    if (S.onRoute) effacer(D.s);
    if (libre && t > libre) { libre = 0; vue = 'suivi'; }
    if (vue !== 'suivi') return;
    const v = S.v, x = S.R.ins[S.mi], pres = x && x.d - S.sFix < 220 && !S.arrived;
    let z = v > 25 ? 14.6 : v > 15 ? 15.5 : v > 8 ? 16.3 : 16.8;
    if (pres) z = Math.max(z, 16.8);
    if (combine) z -= .4;                                  // écran plus petit : un peu plus de recul
    zoomSuivi += (z - zoomSuivi) * Math.min(1, dt * .8);
    const d3 = orient !== '2d';                          // 2D : nord en haut, à plat, un peu plus de recul (comme le site)
    const zoom = zoomSuivi + zoomPlus - (d3 ? 0 : .3);
    if (d3) { map.jumpTo({ center: D.ll, bearing: ((D.cam % 360) + 540) % 360 - 180, pitch: 52, zoom, padding: marges() }); return; }
    // 2D : le nord reste en haut, la route peut partir dans n'importe quel sens. La voiture n'est donc pas calée en bas
    // (bon seulement si l'on roule vers le nord) : la caméra vise un point devant elle, au quart de la zone libre, dans le
    // sens de la marche (cap lissé de la caméra). La voiture glisse ainsi vers le bord opposé : en roulant vers le sud
    // elle est en haut et l'on voit la route en dessous.
    const W = innerWidth - zone.left - zone.right, Hz = innerHeight - zone.top - zone.bottom;
    const lat = D.ll[1] * Math.PI / 180, a = D.cam * Math.PI / 180;
    const m = .25 * Math.min(W, Hz) * 40075016.686 * Math.cos(lat) / (512 * 2 ** zoom);   // pixels → mètres à ce zoom
    const centre = [D.ll[0] + m * Math.sin(a) / (111320 * Math.cos(lat)), D.ll[1] + m * Math.cos(a) / 110540];
    map.jumpTo({ center: centre, bearing: 0, pitch: 0, zoom, padding: { ...zone } });
  }
  const toucher = () => { vue = 'libre'; libre = performance.now() + 10000; };

  /* --- commandes de l'application --- */
  window.LW = {
    pret: true,
    theme(n, f = '') { nuit = !!n; fond = f; document.body.classList.toggle('nuit', estNuit()); const u = style(); if (u !== styleCourant) { styleCourant = u; pret = false; map.setStyle(u, { diff: false }); } },
    zone(l, h, d, b) {                                     // marges en pixels de l'écran
      const k = devicePixelRatio || 1; zone = { left: l / k, top: h / k, right: d / k, bottom: b / k };
      const v = $('#vitesse'); v.style.left = zone.left + 12 + 'px'; v.style.bottom = zone.bottom + 12 + 'px';   // cercle de 74 px, même centre qu'à 66 px
      const a = $('#alerte'); a.style.left = zone.left + 16 + 'px'; a.style.top = zone.top + 16 + 'px';
      const g = $('#vigil'); g.style.left = zone.left + 16 + 'px'; g.style.top = zone.top + 16 + 'px'; placerVigil(); recadrer();
    },
    // tracé suivi : { coords, consignes, arrets, details } ; s = distance déjà parcourue
    trajet(t, s = 0) {
      const path = { points: { coordinates: t.coords }, instructions: t.consignes, details: t.details, time: t.temps, snapped_waypoints: null };
      const ancien = S; S = new GD.Session({ path, stops: t.arrets });
      S.sFix = s; S.disp.s = s; const P = GD.pointAt(S.R, s); S.disp.ll = P.ll; S.disp.brg = S.disp.cam = P.brg;
      if (ancien?.lastFix) S.fix(ancien.lastFix);
      S.update(); variantes = null; placerDurees(); trait = preparerTrait(S.R); trait.max = s; placerReperes(t.arrets);
      vue = 'suivi'; libre = 0; donnees(); recadrer();
    },
    fix(lon, lat, acc, speed, heading, t) {
      moi = { lon, lat };
      if (S) S.fix({ lon, lat, acc, speed, heading, t });
      else { placerVoiture([lon, lat], heading); if (vue === 'suivi' && !variantes && !bornes.length) map.easeTo({ center: [lon, lat], zoom: 14 + zoomPlus, bearing: 0, pitch: 0, padding: { ...zone }, duration: 900, easing: x => x }); }
    },
    vitesse(kmh, limite) {
      const v = $('#vitesse'); v.classList.toggle('on', !combine && kmh >= 0); if (combine || kmh < 0) return;
      $('#kmh span').textContent = kmh; $('#limite').textContent = limite > 0 ? limite : ''; v.classList.toggle('trop', limite > 0 && kmh > limite + 2);
    },
    variantes(l) { variantes = l && l.length ? l : null; if (!S) { placerReperes(variantes ? variantes[0].arrets : []); placerDurees(); vue = 'suivi'; donnees(); recadrer(); } },
    bornes(l) { bornes = l || []; donnees(); if (!S) { vue = 'suivi'; recadrer(); } },
    semis(l) { semis = l || []; donnees(); },                // bornes du fond de carte : le cadrage ne bouge pas
    // info trafic : entités de trafic.json, properties.on ajouté par l'application ; t = travaux durables affichés
    trafic(l, t = false) { trafic = combine ? [] : l || []; travaux = !!t; donneesTrafic(); },
    alerte(k, texte) {
      const a = $('#alerte'); a.classList.toggle('on', !combine && !!texte); placerVigil(); if (combine || !texte) return;
      a.style.setProperty('--c', TF.COL[k] || '#7d8487'); a.querySelector('.i').style.backgroundImage = `url(${imageTrafic(k)})`; a.querySelector('.t').textContent = texte;
    },
    // zones de vigilance : contenu de vigilance.json, ou null (masquées)
    vigil(j) { zonesVigil = combine || !j ? null : j.zones || []; vigilR = undefined; donneesVigil(); },
    alerteVigil(texte) {
      const g = $('#vigil'); g.classList.toggle('on', !combine && !!texte); if (combine || !texte) return;
      if (!imageVigil) { const d = VG.icon(0), c = document.createElement('canvas'); c.width = d.width; c.height = d.height; c.getContext('2d').putImageData(d, 0, 0); imageVigil = c.toDataURL(); }
      g.querySelector('.i').style.backgroundImage = `url(${imageVigil})`; g.querySelector('.t').textContent = texte; placerVigil();
    },
    fin() { S = null; trait = null; variantes = null; placerReperes([]); placerDurees(); this.vitesse(-1, 0); vue = 'suivi'; donnees(); recadrer(); },
    vue(v) { vue = v; libre = 0; if (S && v === 'trajet') recadrer(); },
    zoom(d) { if (S && vue === 'suivi') zoomPlus = Math.max(-3, Math.min(3, zoomPlus + d)); else { if (S) toucher(); else vue = 'libre'; map.easeTo({ zoom: map.getZoom() + d, duration: 250 }); } },
    glisser(dx, dy) { if (S) toucher(); else vue = 'libre'; const k = devicePixelRatio || 1; map.panBy([dx / k, dy / k], { duration: 0 }); },
    echelle(x, y, f) { if (S) toucher(); else vue = 'libre'; const k = devicePixelRatio || 1, z = map.getZoom() + Math.log2(Math.max(.2, f));
      map.easeTo({ zoom: z, ...(x >= 0 && y >= 0 ? { around: map.unproject([x / k, y / k]) } : {}), duration: 0 }); },
    orient(o) { orient = o === '2d' ? '2d' : '3d'; },
    recentrer() { vue = 'suivi'; libre = 0; zoomPlus = 0; recadrer(); },
    etat: () => ({ role: ROLE, vue, zone, pret, s: S ? S.sFix : null, semis: semis.length, trafic: trafic.length, vigil: vigilL.length, alerteVigil: $('#vigil').classList.contains('on') ? $('#vigil').textContent : null, alerte: $('#alerte').classList.contains('on') ? $('#alerte').textContent : null, style: styleCourant, i: S ? S.mi : null, zoom: map.getZoom(), centre: map.getCenter().toArray(), nuit: estNuit() }),
  };
  addEventListener('resize', () => { map.resize(); recadrer(); });
  image = requestAnimationFrame(boucle);
})();
