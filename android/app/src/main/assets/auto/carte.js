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

  const Q = new URLSearchParams(location.search);
  // position et mode nuit connus de l'application au chargement : pas de passage par la vue de la France ni par le jour
  const depart = (() => { const lon = parseFloat(Q.get('lon')), lat = parseFloat(Q.get('lat')); return isFinite(lon) && isFinite(lat) ? [lon, lat] : null; })();
  let nuit = combine || Q.get('nuit') === '1', fond = '', zone = { left: 0, top: 0, right: 0, bottom: 0 };
  // Agrandissement de la carte (écran central et combiné). Beaucoup d'écrans de voiture (et le DHU) annoncent 160 dpi : MapLibre
  // dessine alors à l'échelle 1, comme sur un ordinateur, et la vue paraît lointaine, noms de rues et tracé minuscules.
  // La carte est donc dessinée dans un cadre plus petit puis agrandie (CSS), pour une échelle d'au moins 1,3 : noms,
  // tracé, flèche et repères grossissent ensemble et la vue se rapproche d'autant, comme Google Maps sur la voiture.
  // Les pastilles (vitesse, alerte) sont hors de la carte : non agrandies.
  const ECHELLE = Math.max(1, 1.3 / (devicePixelRatio || 1));
  document.documentElement.style.setProperty('--echelle', ECHELLE);
  // zone libre en pixels de la carte (zone est en pixels CSS de l'écran) ; taille de la carte en pixels de la carte
  let zc = { ...zone };
  const largeur = () => innerWidth / ECHELLE, hauteur = () => innerHeight / ECHELLE;
  let trafic = [];                  // info trafic (écran central), envoyée par l'application
  let vgLim = 0, limCours = 0;                        // limite de la zone annoncée, limite en cours
  const panneauVigil = () => { $('#vglim').textContent = vgLim && vgLim !== limCours ? vgLim : ''; };
  let zonesVigil = null, vigilR = null, vigilL = [];  // zones de vigilance (vigilance.json), envoyées par l'application
  let S = null, trait = null, variantes = null, bornes = [], semis = [], moi = null, durees = [];
  let orient = '3d';                                  // suivi : '3d' cap en haut, '2d' nord en haut (boussole)
  let finEtape = 0;                                   // vue 'etape' : distance de la prochaine étape sur le tracé
  let vue = 'suivi', zoomPlus = 0, libre = 0, zoomSuivi = 16, dernier = 0, image = 0, reperes = [], pret = false;

  // combiné : toujours le style de nuit, comme le demande Google pour les cartes derrière le volant
  const estNuit = () => combine || nuit;
  const style = () => !combine && fond === 'liberty' ? 'https://tiles.openfreemap.org/styles/liberty' : `../styles/${estNuit() ? 'night' : 'day'}${fond === 'liberty' ? '' : fond}.json`;
  let styleCourant = style();
  document.body.classList.toggle('nuit', estNuit());
  const map = new maplibregl.Map({ container: 'carte', style: styleCourant, center: depart || [2.4, 46.6], zoom: depart ? 14 : 5, attributionControl: false,
    interactive: false, fadeDuration: 0, pixelRatio: Math.min((devicePixelRatio || 1) * ECHELLE, combine ? 1 : 2), maxPitch: 60 });
  const couleurs = () => estNuit() ? { line: '#5f9dff', casing: '#1d2c40', alt: '#4d6f9e' } : { line: '#1f6fe5', casing: '#ffffff', alt: '#9cc0f0' };

  /* --- calques du tracé (mêmes largeurs et couleurs que le site) --- */
  map.on('style.load', () => {
    pret = true;
    // Sans transitions de style. Chaque mise à jour de la progression (line-gradient) lançait un fondu de 300 ms, et la
    // suivante arrivait avant la fin : MapLibre se croyait toujours en animation et redessinait la carte à fond (55 images/s).
    if (map.style && map.style.stylesheet) map.style.stylesheet.transition = { duration: 0, delay: 0 };
    // tracé sous les noms et numéros de routes, qui restent lisibles au volant
    // et au-dessus de tout le reste : Liberty a des flèches de sens unique avant ses ponts et ses bâtiments 3D
    const lay = map.getStyle().layers, noms = lay[lay.findLastIndex(l => l.type !== 'symbol') + 1]?.id;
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

  /* --- info trafic (écran central) : mêmes icônes et mêmes règles que le site (js/trafic.js, js/app.js) --- */
  // seulement les événements du tracé (on = 1, calculé par l'application), une icône ronde par événement, sans portion
  // de route colorée ; rien sans tracé.
  const filtreTrafic = () => ['all', ['==', ['geometry-type'], 'Point'], ['==', ['get', 'on'], 1]];
  function calquesTrafic() {
    TF.addImages(map, '../');
    map.addSource('trafic', { type: 'geojson', data: FC([]) });
    map.addLayer({ id: 'trafic-p', type: 'symbol', source: 'trafic', filter: filtreTrafic(),
      layout: { 'icon-image': ['get', 'img'], 'icon-allow-overlap': true, 'symbol-sort-key': ['get', 'rk'],
        'icon-size': ['interpolate', ['linear'], ['zoom'], 5, .55, 10, .72, 14, .82] } });
  }
  function donneesTrafic() {
    if (!pret || combine || !map.getSource('trafic')) return;
    const f = [];
    for (const x of trafic) {
      if (x.properties.on !== 1) continue;
      const p = TF.prep(x.properties), c = x.geometry.coordinates;
      f.push({ type: 'Feature', geometry: { type: 'Point', coordinates: x.geometry.type === 'LineString' ? TF.midAlong(c) : c }, properties: p });
    }
    map.getSource('trafic').setData(FC(f));
  }
  /* --- zones de vigilance (écran central) : pictogramme au début de chaque zone du tracé (js/vigilance.js) --- */
  function calquesVigil() {
    VG.addImages(map);
    map.addSource('vigil', { type: 'geojson', data: FC([]) });
    map.addLayer({ id: 'vigil-p', type: 'symbol', source: 'vigil', minzoom: 8, filter: ['==', ['geometry-type'], 'Point'],
      layout: { 'icon-image': ['get', 'img'], 'icon-size': ['interpolate', ['linear'], ['zoom'], 8, .75, 13, 1.05], 'icon-anchor': 'center', 'icon-allow-overlap': true } });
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
    if (T.s >= 0 && Math.abs(T.max - T.s) < Math.max(.5, 3 * mpp)) return;   // 3 px, sous la flèche de la voiture
    T.s = T.max;
    const P = GD.pointAt(R, T.max), i = Math.min(P.i, R.n - 2), L = R.cum[i + 1] - R.cum[i], t = L ? (T.max - R.cum[i]) / L : 0, b = T.blocs[k];
    const m = T.merc[i] + (T.merc[i + 1] - T.merc[i]) * t, m0 = T.merc[b.a], m1 = T.merc[b.b], f = m1 > m0 ? Math.max(0, Math.min(1, (m - m0) / (m1 - m0))) : 0, C = couleurs();
    map.setPaintProperty('cours', 'line-gradient', ['step', ['line-progress'], 'rgba(0,0,0,0)', f, C.line]);
    map.setPaintProperty('cours-b', 'line-gradient', ['step', ['line-progress'], 'rgba(0,0,0,0)', f, C.casing]);
  }

  /* --- caméra --- */
  // zone libre (hors bandeaux d'Android Auto) : la voiture y est placée vers 83 % de la hauteur sur l'écran central, pour
  // voir loin devant comme Google Maps (vers 78 % sur le combiné, plus petit, entre bandeau et pastille d'arrivée)
  function marges() {
    const H = hauteur(), h = Math.max(60, H - zc.top - zc.bottom);
    return { left: zc.left, right: zc.right, bottom: zc.bottom, top: Math.min(H - zc.bottom - 50, zc.top + h * (combine ? .56 : .66)) };
  }
  function cadrer(points, duree = 500) {
    if (points.length < 1) return;
    const b = points.reduce((a, p) => a.extend(p), new maplibregl.LngLatBounds(points[0], points[0]));
    const e = ECHELLE, m = { left: zc.left + 36 / e, right: zc.right + 36 / e, top: zc.top + 48 / e, bottom: zc.bottom + 28 / e };   // marges : mêmes pixels d'écran qu'avant l'agrandissement
    // écran très bas : les marges ne doivent pas dépasser la place disponible
    if (m.left + m.right > largeur() - 60) m.left = m.right = 20;
    if (m.top + m.bottom > hauteur() - 60) m.top = m.bottom = 12;
    map.setPadding({ left: 0, right: 0, top: 0, bottom: 0 });
    map.fitBounds(b, { padding: m, bearing: 0, pitch: 0, duration: duree, maxZoom: 16 });
  }
  function recadrer() {
    if (S) { if (vue === 'trajet') cadrer(S.R.c.slice(GD.segAt(S.R, S.sFix))); else if (vue === 'etape') cadrer(S.R.c.slice(GD.segAt(S.R, S.sFix), GD.segAt(S.R, finEtape) + 2)); else if (vue === 'suivi') map.setPadding(marges()); return; }
    if (variantes) return cadrer(variantes.flatMap(v => v.c));
    if (bornes.length) return cadrer([...bornes.map(b => [b.lon, b.lat]), ...(moi ? [[moi.lon, moi.lat]] : [])]);
    if (moi) { map.setPadding({ ...zc }); map.easeTo({ center: [moi.lon, moi.lat], zoom: 14 + zoomPlus, bearing: 0, pitch: 0, duration: 500 }); }
  }
  // Cadence (le téléphone dessine la carte pour la voiture, souvent deux à la fois avec le combiné, et chauffe) :
  // en roulant, assez d'images pour que la carte ne glisse pas de plus de PAS pixels de l'une à l'autre, entre MINI et
  // CADENCE images/s. En ligne droite la carte défile lentement (une dizaine d'images/s suffisent) ; dans un virage ou un
  // rond-point elle tourne vite et la cadence remonte aussitôt. À l'arrêt (moins de 1 m/s), 4 vérifications par seconde.
  // Dans tous les cas, rien n'est redessiné si la flèche et la caméra n'ont pas bougé.
  const CADENCE = combine ? 10 : 24, MINI = combine ? 4 : 8, PAS = 2;
  let ecran = 0, capPrec = null, zPrec = null;          // défilement estimé, en pixels de la carte par seconde
  // translation (vitesse / mètres par pixel, plus forte en bas de la vue inclinée), rotation au bord de la carte, zoom
  function defilement(dt, D, zoom, d3) {
    const R = .5 * Math.hypot(largeur(), hauteur()), mpp = 156543.03 * Math.cos(D.ll[1] * Math.PI / 180) / 2 ** zoom;
    const tr = S.v / mpp * (d3 ? 1.8 : 1);
    const rot = d3 && capPrec != null ? ecartCap(D.cam, capPrec) * Math.PI / 180 * R / dt : 0;
    const zm = zPrec != null ? Math.abs(zoom - zPrec) * Math.LN2 * R / dt : 0;
    capPrec = d3 ? D.cam : null; zPrec = zoom;
    ecran = Math.max(tr + rot + zm, ecran * Math.exp(-dt / .5));   // monte tout de suite, redescend en une demi-seconde
  }
  const cadence = () => Math.max(MINI, Math.min(CADENCE, ecran / PAS));
  // sans guidage, la boucle ne fait que vérifier deux fois par seconde si un guidage a commencé
  const intervalle = () => (!S ? 500 : S.v > 1 ? 1000 / cadence() : 250);
  let enPause = false;                                    // autre appli à l'écran : plus d'animation (LW.pause)
  let cam = null, fleche = null;                          // dernière caméra et dernière flèche envoyées à MapLibre
  const proche = (a, b, e) => Math.abs(a - b) < e;
  const ecartCap = (a, b) => Math.abs(((a - b) % 360 + 540) % 360 - 180);
  // caméra inchangée à moins de 0,1 pixel près : pas de jumpTo, donc pas d'image
  function viser(c) {
    const k = JSON.stringify(c.padding || null);
    if (cam && cam.k === k && proche(c.zoom, cam.zoom, .002) && ecartCap(c.bearing, cam.bearing) < .05 && proche(c.pitch, cam.pitch, .05)
      && proche(c.center[0], cam.center[0], 1e-6) && proche(c.center[1], cam.center[1], 1e-6)) return;
    cam = { ...c, k }; moiQuiBouge = true; map.jumpTo(c); moiQuiBouge = false; redessiner = true;
  }
  // caméra déplacée ailleurs (aperçu, recentrage, doigt, redimensionnement) : la mémoire ne vaut plus
  let moiQuiBouge = false;
  map.on('move', () => { if (!moiQuiBouge) cam = null; });
  addEventListener('resize', () => { cam = null; });
  // La boucle dort entre deux images utiles (minuterie, puis image suivante de l'écran) au lieu d'être réveillée
  // 60 fois par seconde pour rien.
  let attente = 0;
  function prochaine() { clearTimeout(attente); attente = setTimeout(() => { image = requestAnimationFrame(boucle); }, Math.max(0, intervalle() - 8)); }
  // Voiture (élément posé sur la carte) et caméra déplacées dans cette image-ci : la carte est redessinée tout de suite,
  // dans la même image, et non à la suivante (sinon deux images envoyées à la voiture par déplacement, carte en retard)
  let redessiner = false;
  function boucle(t) { redessiner = false; etape(t); if (redessiner) map.redraw(); }
  function etape(t) {
    if (enPause) return;
    prochaine();
    if (!S) { dernier = t; return; }
    const dt = Math.min(.6, (t - dernier) / 1000); dernier = t;
    const D = S.display(dt);
    if (!fleche || !proche(D.ll[0], fleche[0], 1e-6) || !proche(D.ll[1], fleche[1], 1e-6) || ecartCap(D.brg, fleche[2]) > .1) {
      fleche = [D.ll[0], D.ll[1], D.brg]; placerVoiture(D.ll, D.brg); redessiner = true;
    }
    if (S.onRoute) effacer(D.s);
    if (libre && t > libre) { libre = 0; vue = 'suivi'; }
    if (dt <= 0) return;
    if (vue !== 'suivi') { capPrec = zPrec = null; return defilement(dt, D, map.getZoom(), false); }
    const v = S.v, x = S.R.ins[S.mi], pres = x && x.d - S.sFix < 220 && !S.arrived;
    // la vue ne recule vraiment qu'au-delà de 60 km/h (v en m/s), comme Google Maps
    let z = v > 25 ? 15.2 : v > 16.5 ? 15.8 : v > 8 ? 16.5 : 16.8;
    if (pres) z = Math.max(z, 16.8);
    if (combine) z -= .2;                                  // écran plus petit : à peine plus de recul
    zoomSuivi += (z - zoomSuivi) * Math.min(1, dt * .8);
    const d3 = orient !== '2d';                          // 2D : nord en haut, à plat, un peu plus de recul (comme le site)
    const zoom = zoomSuivi + zoomPlus - (d3 ? 0 : .3);
    defilement(dt, D, zoom, d3);
    if (d3) { viser({ center: D.ll, bearing: ((D.cam % 360) + 540) % 360 - 180, pitch: 52, zoom, padding: marges() }); return; }
    // 2D : le nord reste en haut, la route peut partir dans n'importe quel sens. La voiture n'est donc pas calée en bas
    // (bon seulement si l'on roule vers le nord) : la caméra vise un point devant elle, au quart de la zone libre, dans le
    // sens de la marche (cap lissé de la caméra). La voiture glisse ainsi vers le bord opposé : en roulant vers le sud
    // elle est en haut et l'on voit la route en dessous.
    const W = largeur() - zc.left - zc.right, Hz = hauteur() - zc.top - zc.bottom;
    const lat = D.ll[1] * Math.PI / 180, a = D.cam * Math.PI / 180;
    const m = .25 * Math.min(W, Hz) * 40075016.686 * Math.cos(lat) / (512 * 2 ** zoom);   // pixels → mètres à ce zoom
    const centre = [D.ll[0] + m * Math.sin(a) / (111320 * Math.cos(lat)), D.ll[1] + m * Math.cos(a) / 110540];
    viser({ center: centre, bearing: 0, pitch: 0, zoom, padding: { ...zc } });
  }
  const toucher = () => { vue = 'libre'; libre = performance.now() + 10000; };
  // Hors guidage, la carte suit la voiture. Le GPS d'un téléphone immobile bouge de quelques centimètres à chaque
  // position (toutes les 2 à 5 s) : chaque recentrage animé, c'était 0,9 s de dessin à pleine cadence pour rien.
  // La caméra n'est donc déplacée que si la voiture est à plus de 2 pixels du centre, ou si zoom, cap ou marges changent.
  function suivreRepos(lon, lat) {
    const z = 14 + zoomPlus, c = map.getCenter(), p = map.getPadding(), cl = Math.cos(lat * Math.PI / 180);
    const mpp = 156543.03 * cl / 2 ** z, ecart = Math.hypot((lon - c.lng) * 111320 * cl, (lat - c.lat) * 110540);
    const memes = ['left', 'top', 'right', 'bottom'].every(k => Math.abs((p[k] || 0) - (zc[k] || 0)) < .5);
    if (memes && Math.abs(map.getZoom() - z) < .01 && Math.abs(map.getBearing()) < .1 && map.getPitch() < .1 && ecart < 2 * mpp) return;
    map.easeTo({ center: [lon, lat], zoom: z, bearing: 0, pitch: 0, padding: { ...zc }, duration: 900, easing: x => x });
  }

  /* --- commandes de l'application --- */
  window.LW = {
    pret: true,
    theme(n, f = '') { nuit = !!n; fond = f; document.body.classList.toggle('nuit', estNuit()); const u = style(); if (u !== styleCourant) { styleCourant = u; pret = false; map.setStyle(u, { diff: false }); } },
    zone(l, h, d, b) {                                     // marges en pixels de l'écran
      const k = devicePixelRatio || 1; zone = { left: l / k, top: h / k, right: d / k, bottom: b / k };
      const e = k * ECHELLE; zc = { left: l / e, top: h / e, right: d / e, bottom: b / e };
      const v = $('#vitesse'); v.style.left = zone.left + 12 + 'px'; v.style.bottom = zone.bottom + 12 + 'px';   // cercle de 74 px, même centre qu'à 66 px
      const a = $('#alerte'); a.style.left = zone.left + 16 + 'px'; a.style.top = zone.top + 16 + 'px';
      recadrer();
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
      else if (enPause) return;                              // au retour, l'application renvoie la dernière position
      else { placerVoiture([lon, lat], heading); if (vue === 'suivi' && !variantes && !bornes.length) suivreRepos(lon, lat); }
    },
    vitesse(kmh, limite) {
      const v = $('#vitesse'); v.classList.toggle('on', !combine && kmh >= 0); if (combine || kmh < 0) return;
      limCours = limite; panneauVigil();
      $('#kmh span').textContent = kmh; $('#limite').textContent = limite > 0 ? limite : ''; v.classList.toggle('trop', limite > 0 && kmh > limite + 2);
    },
    variantes(l) { variantes = l && l.length ? l : null; if (!S) { placerReperes(variantes ? variantes[0].arrets : []); placerDurees(); vue = 'suivi'; donnees(); recadrer(); } },
    bornes(l) { bornes = l || []; donnees(); if (!S) { vue = 'suivi'; recadrer(); } },
    semis(l) { semis = l || []; donnees(); },                // bornes du fond de carte : le cadrage ne bouge pas
    // info trafic : entités de trafic.json, properties.on ajouté par l'application
    trafic(l) { trafic = combine ? [] : l || []; donneesTrafic(); },
    // pastille du prochain événement (coin haut gauche de la zone libre) : icône ronde du cas (k, ty) et texte
    alerte(k, texte, ty) {
      const a = $('#alerte'); a.classList.toggle('on', !combine && !!texte); if (combine || !texte) return;
      a.querySelector('.i').style.backgroundImage = `url(${TF.iconUrl(TF.iconKey(k, ty), '../')})`; a.querySelector('.t').textContent = texte;
    },
    // zones de vigilance : contenu de vigilance.json, ou null (masquées)
    vigil(j) { zonesVigil = combine || !j ? null : j.zones || []; vigilR = undefined; donneesVigil(); },
    // zone de vigilance en cours ou à venir (texte de l'application) : anneau orange autour du compteur, qui se vide
    // jusqu'à la fin de la zone (zone retrouvée ici sur le tracé), distance à côté, avec la limite de la zone si elle diffère de la limite en cours
    alerteVigil(texte) {
      const on = !combine && !!texte, dans = on && /encore/.test(texte), v = $('#vitesse');
      const s = S ? S.sFix : 0, z = on ? vigilL.find(x => x.d + x.len > s - 50 && x.d - s < 3100) : null;
      v.classList.toggle('vg', on); v.classList.toggle('vg-in', dans); vgLim = z?.v || 0; panneauVigil();
      v.style.setProperty('--vgp', dans && z ? Math.max(0, Math.min(1, (z.d + z.len - s) / z.len)).toFixed(3) : 1);
      const g = $('#vigil'); g.classList.toggle('on', on); if (!on) return;
      const m = texte.match(/(encore|dans) (.+)$/);
      g.querySelector('span').textContent = m ? (m[1] === 'encore' ? 'encore ' + m[2] : 'vigilance dans ' + m[2]) : 'Zone de vigilance';
    },
    fin() { S = null; trait = null; variantes = null; placerReperes([]); placerDurees(); this.vitesse(-1, 0); vue = 'suivi'; donnees(); recadrer(); },
    vue(v, d) { vue = v; libre = 0; if (d != null) finEtape = d; if (S && v !== 'suivi') recadrer(); },
    // carte cachée : boucle d'animation arrêtée ; au retour, la flèche repart de la position actuelle, sans rattrapage
    pause(oui) {
      if (oui === enPause) return; enPause = oui; cancelAnimationFrame(image); clearTimeout(attente);
      if (oui) return map.stop();
      if (S) S.disp.s = S.sFix;
      dernier = performance.now(); image = requestAnimationFrame(boucle);
    },
    zoom(d) { if (S && vue === 'suivi') zoomPlus = Math.max(-3, Math.min(3, zoomPlus + d)); else { if (S) toucher(); else vue = 'libre'; map.easeTo({ zoom: map.getZoom() + d, duration: 250 }); } },
    glisser(dx, dy) { if (S) toucher(); else vue = 'libre'; const k = (devicePixelRatio || 1) * ECHELLE; map.panBy([dx / k, dy / k], { duration: 0 }); },
    echelle(x, y, f) { if (S) toucher(); else vue = 'libre'; const k = (devicePixelRatio || 1) * ECHELLE, z = map.getZoom() + Math.log2(Math.max(.2, f));
      map.easeTo({ zoom: z, ...(x >= 0 && y >= 0 ? { around: map.unproject([x / k, y / k]) } : {}), duration: 0 }); },
    orient(o) { orient = o === '2d' ? '2d' : '3d'; },
    recentrer() { vue = 'suivi'; libre = 0; zoomPlus = 0; recadrer(); },
    etat: () => ({ role: ROLE, vue, zone, echelle: ECHELLE, pret, s: S ? S.sFix : null, semis: semis.length, trafic: trafic.length, vigil: vigilL.length, alerteVigil: $('#vigil').classList.contains('on') ? $('#vigil span').textContent : null, alerte: $('#alerte').classList.contains('on') ? $('#alerte').textContent : null, style: styleCourant, i: S ? S.mi : null, zoom: map.getZoom(), centre: map.getCenter().toArray(), nuit: estNuit() }),
  };
  addEventListener('resize', () => { map.resize(); recadrer(); });
  image = requestAnimationFrame(boucle);
})();
