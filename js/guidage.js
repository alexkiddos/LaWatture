/* ============================================================================
   guidage.js — guidage pas à pas sur un trajet GraphHopper (api.lawatture.fr)

   Le trajet choisi (« Planifier » puis « Démarrer ») est figé en un tracé préparé :
   distance et temps cumulés en chaque point, consignes (virages) et étapes repérées
   par leur distance depuis le départ. Ensuite, tout est un calcul de position sur ce tracé :

     position (GPS ou simulation)
       → projection sur le tracé (fenêtre autour de la dernière position connue,
         pour ne pas sauter sur une autre portion quand le tracé repasse près de lui-même)
       → distance parcourue, écart au tracé, prochaine consigne, temps restant
       → annonces vocales (une seule fois chacune, plus tôt quand on roule vite)
       → hors du tracé quelques secondes ou à contresens : signalé (événement 'lost'), jamais de recalcul
         automatique ; l'interface propose de guider vers le tracé (restart). Recalcul complet seulement
         sur demande (reroute : étape ajoutée / retirée, options), avec le cap de la voiture.

   Entre deux positions (1 par seconde), la flèche avance le long du tracé à la vitesse
   mesurée : le mouvement reste fluide (display()).

   Aucune dépendance à la page : index.html fournit la carte et l'interface
   (session.onState / session.onEvent).
   ========================================================================== */
(function (global) {
  'use strict';
  global.LW2 = global.LW2 || {};
  const RAD = Math.PI / 180;

  /* ----------------------------- Géométrie ----------------------------- */
  // distance en mètres entre deux [lon, lat]
  const hav = (a, b) => {
    const s = Math.sin((b[1] - a[1]) * RAD / 2) ** 2 + Math.cos(a[1] * RAD) * Math.cos(b[1] * RAD) * Math.sin((b[0] - a[0]) * RAD / 2) ** 2;
    return 12742e3 * Math.asin(Math.sqrt(s));
  };
  // cap de a vers b, en degrés (0 = nord, sens horaire)
  const bearing = (a, b) => {
    const y = Math.sin((b[0] - a[0]) * RAD) * Math.cos(b[1] * RAD);
    const x = Math.cos(a[1] * RAD) * Math.sin(b[1] * RAD) - Math.sin(a[1] * RAD) * Math.cos(b[1] * RAD) * Math.cos((b[0] - a[0]) * RAD);
    return (Math.atan2(y, x) / RAD + 360) % 360;
  };
  const angDiff = (a, b) => Math.abs(((a - b) % 360 + 540) % 360 - 180);
  const angLerp = (a, b, t) => { const d = ((b - a) % 360 + 540) % 360 - 180; return (a + d * t + 360) % 360; };
  const clamp = (v, a, b) => Math.max(a, Math.min(b, v));

  /* ------------------------- Préparation du trajet ------------------------- */
  // indices (dans coords) des points demandés, dans l'ordre (même logique que splitIdx d'index.html)
  function waypointIdx(coords, wps) {
    const idx = [0];
    for (let j = 1; j < wps.length - 1; j++) {
      let k = idx[j - 1], best = Infinity;
      for (let i = idx[j - 1]; i < coords.length; i++) {
        const d = (coords[i][0] - wps[j][0]) ** 2 + (coords[i][1] - wps[j][1]) ** 2;
        if (d < best) { best = d; k = i; }
      }
      idx.push(k);
    }
    idx.push(coords.length - 1);
    return idx;
  }

  // path : tracé GraphHopper (points.coordinates, instructions, details, snapped_waypoints)
  // stops : lieux du trajet après le départ, dans l'ordre, chacun avec `wp` = indice de son point
  //         dans les points demandés (les points de passage, sans étape, n'y figurent pas)
  function prepare(path, stops) {
    const c = path.points.coordinates, n = c.length;
    const cum = new Float64Array(n), tcum = new Float64Array(n), brg = new Float32Array(n);
    for (let i = 1; i < n; i++) cum[i] = cum[i - 1] + hav(c[i - 1], c[i]);
    for (let i = 0; i < n - 1; i++) brg[i] = bearing(c[i], c[i + 1]);
    brg[n - 1] = brg[n - 2] || 0;
    // segments de moins de 1 m (points confondus) : cap du segment voisin, sinon cap 0 parasite
    for (let i = 1; i < n - 1; i++) if (cum[i + 1] - cum[i] < 1) brg[i] = brg[i - 1];
    for (let i = n - 3; i >= 0; i--) if (cum[i + 1] - cum[i] < 1) brg[i] = brg[i + 1];
    // temps : chaque consigne couvre un intervalle de points, sa durée est répartie selon les longueurs
    const ins = (path.instructions || []).map((x, k) => ({ k, sign: x.sign, text: x.text || '', street: x.street_name || '',
      ref: x.street_ref || '', exit: x.exit_number || 0, dref: x.street_destination_ref || '', dest: x.street_destination || '', jct: x.motorway_junction || '', a: x.interval[0], b: x.interval[1], time: x.time / 1000, dist: x.distance }));
    if (ins.length) {
      for (const x of ins) {
        const L = cum[x.b] - cum[x.a] || 1;
        for (let i = x.a + 1; i <= x.b; i++) tcum[i] = tcum[x.a] + x.time * (cum[i] - cum[x.a]) / L;
      }
    } else for (let i = 1; i < n; i++) tcum[i] = (path.time / 1000) * cum[i] / (cum[n - 1] || 1);
    // numéro de route (street_ref) au début de chaque consigne, s'il manque dans la consigne
    for (const [a, b, ref] of path.details?.street_ref || []) for (const x of ins) if (!x.ref && ref && x.a >= a && x.a < b) x.ref = ref;
    for (const x of ins) { x.d = cum[x.a]; x.said = {}; }
    // angle réel de la manœuvre, mesuré sur le tracé (cap 30 m avant → cap 30 m après). Positif = vers la droite.
    // Rond-point : la consigne de GraphHopper couvre aussi la route qui suit, jusqu'à la manœuvre suivante. L'angle est donc
    // mesuré à la vraie sortie de l'anneau (détail « roundabout »), en ignorant les 8 m de courbe d'entrée et de sortie.
    // Anciens trajets enregistrés, sans ce détail : fin de la consigne. Sert au pictogramme et à la phrase.
    const R0 = { c, n, cum, tcum, brg, total: cum[n - 1] };
    const capAt = (d0, d1) => bearing(pointAt(R0, d0).ll, pointAt(R0, d1).ll);
    const rings = (path.details?.roundabout || []).filter(([, , v]) => v === true || v === 'true');
    for (const x of ins) {
      const q = x.sign === 6 && rings.find(([a, b]) => a <= x.a + 1 && b > x.a);
      const d = q ? cum[q[0]] : x.d, out = q ? cum[Math.min(q[1], Math.max(x.b, x.a + 1))] : x.sign === 6 ? cum[x.b] : d;
      // fin de la manœuvre : sortie de l'anneau d'un rond-point (la consigne y reste affichée), sinon son point
      x.out = q ? Math.max(x.d, out) : x.d;
      // l'anneau n'a pas de numéro : celui de la route prise en sortant (à moins de 150 m, avant la consigne suivante)
      if (q && !x.ref) x.ref = (path.details?.street_ref || []).find(([a, b, v]) => v && b > q[1] && a < Math.max(x.b, q[1] + 1) && cum[Math.max(a, q[1])] - cum[q[1]] <= 150)?.[2] || '';
      if (d < 1 || out >= cum[n - 1] - 1) { x.delta = 0; continue; }
      const near = q ? 8 : 0, far = q ? 45 : 30;
      const in1 = d > near + 1 ? d - near : d, out0 = out + near < cum[n - 1] - 1 ? out + near : out;
      x.delta = ((capAt(out0, out + far) - capAt(Math.max(0, d - far), in1)) % 360 + 540) % 360 - 180;
    }
    for (const x of ins) x.kind = kindOf(x);
    // limitations de vitesse (si le serveur les donne : détail max_speed)
    const speed = (path.details?.max_speed || []).filter(([, , v]) => v > 0).map(([a, b, v]) => ({ d0: cum[a], d1: cum[b], v }));
    const wpi = waypointIdx(c, path.snapped_waypoints?.coordinates || [c[0], ...stops.map(s => [s.lon, s.lat])]);
    // ci : indice du point dans le tracé, donné directement (tracé recomposé avec des détours de recharge)
    const st = stops.map(s => { const i = s.ci != null ? Math.min(n - 1, s.ci) : wpi[s.wp] ?? n - 1; return { ...s, ci: i, d: cum[i], t: tcum[i] }; });
    // étape hors de la trace principale (détour) : ea, eb = rangs de la sortie et du retour ; d0, d1 : leurs distances. Les
    // manœuvres du détour sont marquées (bandeau vert), la première porte le nom de l'étape (« vers la borne … »)
    for (const q of st) if (q.ea != null) {
      q.d0 = cum[Math.min(n - 1, q.ea)]; q.d1 = cum[Math.min(n - 1, q.eb)];
      let prem = true;
      for (const x of ins) if (x.sign !== 4 && x.d >= q.d0 - 40 && x.d <= q.d1 + 10) {
        x.det = true;
        if (prem && !['straight', 'stop'].includes(x.kind) && x.d < q.d) { x.vers = (q.charge ? 'la borne ' : '') + (q.name || 'l\'étape'); x.versB = !!q.charge; prem = false; }
      }
    }
    const buts = stops.map(q => q.name || '').concat(stops.map(q => q.label || ''));
    ins.forEach((x, i) => {
      sortie(x, ins[i - 1]); x.dir = direction(x, buts);
      // bretelle qui porte encore le numéro de la route quittée : « sortie 3a vers la N 814 » tromperait
      if (x.num && x.ref && (path.details?.street_ref || []).some(([a, b, v]) => v === x.ref && a < x.a && b >= x.a)) x.ref = '';
    });
    return { c, n, cum, tcum, brg, ins, speed, stops: st, total: cum[n - 1], time: tcum[n - 1], profil: path.profil };
  }

  // Sortie numérotée : le serveur l'écrit « Sortie 3a · Porte d’Angleterre » (numéro et nom lus dans OpenStreetMap).
  // num : numéro, sauf s'il est déjà donné par la consigne d'avant (fourche dans la même bretelle) ; nom : nom de la sortie,
  // s'il n'est pas déjà parmi les directions.
  const SORTIE = /^Sortie (\d\S*)(?: · (.+))?$/;
  function sortie(x, prec) {
    const m = SORTIE.exec(x.jct);
    x.num = m && ![4, 5, 6].includes(x.sign) && !(prec && prec.jct === x.jct) ? m[1] : '';
    const s = t => plat(t).replace(/[^a-z0-9]/g, '');
    x.nom = x.num && m[2] && !s(x.dest).includes(s(m[2])) ? m[2] : '';
  }

  // Direction des panneaux (OpenStreetMap, par GraphHopper) : deux noms au plus, d'abord celui d'une étape du trajet ;
  // sinon le nom de la sortie d'autoroute. Rien d'inventé : souvent vide. « Toutes directions » seulement à défaut de ville.
  const plat = t => t.normalize('NFD').replace(/[\u0300-\u036f]/g, '').toLowerCase();
  function direction(x, buts) {
    const tous = [...new Set(x.dest.split(/[,;]/).map(t => t.trim()).filter(Boolean))], villes = tous.filter(t => !/^(toutes|autres) directions$/i.test(t)), l = villes.length ? villes : tous;
    if (!l.length) return SORTIE.test(x.jct) ? '' : x.jct;
    const b = buts.map(plat), vu = t => b.some(n => n && (n.includes(plat(t)) || plat(t).split(/[ -]/)[0] === n.split(/[ ,-]/)[0]));
    return [...l.filter(vu), ...l.filter(t => !vu(t))].slice(0, 2).join(', ');
  }
  // Portion du tracé couverte par la flèche blanche de la manœuvre : [début, fin], ou null (tout droit, arrivée, étape)
  function arrowOf(R, x) {
    if (!x || ['straight', 'flag', 'stop'].includes(x.kind)) return null;
    // bretelle : la voie s'écarte lentement, la flèche va plus loin
    const nx = R.ins[x.k + 1], fin = Math.min(R.total, x.out + (Math.abs(x.sign) === 7 ? 90 : 38), nx && nx.sign !== 5 && nx.sign !== 4 && nx.d - x.out > 20 ? nx.d - 4 : Infinity);
    return fin - x.d < 8 ? null : [Math.max(0, x.d - 28), fin];
  }
  // valeur lue sur une ligne brisée [[x, y], …], constante aux deux bouts
  const brisee = (L, x) => { if (x <= L[0][0]) return L[0][1]; for (let i = 1; i < L.length; i++) { const [a, p] = L[i - 1], [b, q] = L[i]; if (x <= b) return p + (q - p) * (x - a) / (b - a); } return L.at(-1)[1]; };
  // Zoom du suivi selon la vitesse (m/s) : continu, pour ne pas aller et venir autour d'un palier (90 km/h par exemple)
  const zoomVitesse = v => brisee([[7, 16.8], [14, 16.4], [19, 15.8], [28, 15.2]], v);
  // Zoom à l'approche d'une manœuvre (0 : zoom selon la vitesse) : environ 12 s avant, entre 150 et 400 m ; plus près au rond-point
  // et en ville. « deja » : approche déjà commencée, elle continue même si on ralentit
  function zoomOf(x, dist, v, deja = false) {
    if (!x || x.kind === 'straight' && x.sign !== 5) return 0;
    if (dist > (deja ? 450 : Math.min(400, Math.max(150, v * 12)))) return 0;
    return x.sign === 6 ? 17.4 : brisee([[8, 17.4], [14, 16.9]], v);
  }

  // segment contenant la distance s (recherche dichotomique)
  function segAt(R, s) {
    let lo = 0, hi = R.n - 1;
    while (hi - lo > 1) { const m = (lo + hi) >> 1; if (R.cum[m] <= s) lo = m; else hi = m; }
    return lo;
  }
  // point du tracé à la distance s : coordonnées, cap du segment, temps écoulé
  function pointAt(R, s) {
    s = clamp(s, 0, R.total);
    const i = segAt(R, s), j = Math.min(i + 1, R.n - 1), L = R.cum[j] - R.cum[i], t = L ? (s - R.cum[i]) / L : 0;
    const a = R.c[i], b = R.c[j];
    return { ll: [a[0] + (b[0] - a[0]) * t, a[1] + (b[1] - a[1]) * t], brg: R.brg[i], t: R.tcum[i] + (R.tcum[j] - R.tcum[i]) * t, i };
  }

  // Cap de la flèche et de la caméra 3D : tangente au tracé sous le curseur, mesurée entre r mètres derrière et r mètres
  // devant. Ne dépend que de la position : la rotation est continue, sans retard ni avance (Trace.tangente en Kotlin).
  function tangent(R, s, r) {
    s = clamp(s, 0, R.total);
    const a = pointAt(R, s - r).ll, b = pointAt(R, s + r).ll;
    return hav(a, b) < r * .5 ? R.brg[segAt(R, s)] : bearing(a, b);      // demi-tour sur place : cap du segment
  }

  // projection d'une position sur le tracé, entre les distances s0 et s1 (tout le tracé par défaut).
  // hdg (cap de la voiture) : là où le tracé passe deux fois au même endroit en sens inverse (demi-tour au bout d'une
  // impasse, borne de recharge), la portion parcourue dans le sens de la marche l'emporte
  function project(R, p, s0 = 0, s1 = Infinity, hdg = null) {
    const K = Math.cos(p[1] * RAD), M = 111195;
    const i0 = segAt(R, Math.max(0, s0)), i1 = Math.min(R.n - 2, segAt(R, Math.min(R.total, s1)) + 1);
    let best = { off: Infinity, s: 0, i: 0 };
    for (let i = i0; i <= i1; i++) {
      const a = R.c[i], b = R.c[i + 1];
      const ax = (a[0] - p[0]) * K * M, ay = (a[1] - p[1]) * M, bx = (b[0] - p[0]) * K * M, by = (b[1] - p[1]) * M;
      const dx = bx - ax, dy = by - ay, L2 = dx * dx + dy * dy;
      const t = L2 ? clamp(-(ax * dx + ay * dy) / L2, 0, 1) : 0;
      const off = Math.hypot(ax + dx * t, ay + dy * t), pen = hdg != null && angDiff(R.brg[i], hdg) > 100 ? 40 : 0;
      if (off + pen < (best.eff ?? Infinity)) best = { off, eff: off + pen, s: R.cum[i] + (R.cum[i + 1] - R.cum[i]) * t, i };
    }
    return best;
  }

  /* ------------------------------ Consignes ------------------------------ */
  // Catégorie d'une consigne. Pour les virages, l'angle mesuré sur le tracé décide (légèrement / tournez /
  // fortement / demi-tour), pour que le pictogramme et la phrase correspondent au virage réel.
  function kindOf(x) {
    const s = x.sign;
    if (s === 4) return 'flag';
    if (s === 5) return 'stop';
    if (s === 6) return 'roundabout';
    if (s === 7) return 'keep-right';
    if (s === -7) return 'keep-left';
    if (s === -98 || s === -8 || s === 8) return 'uturn';
    // « continuez » alors que la route tourne nettement : le virage est dessiné et annoncé
    if (s === 0 && Math.abs(x.delta || 0) >= 40) return x.delta > 0 ? 'follow-right' : 'follow-left';
    if (!(Math.abs(s) >= 1 && Math.abs(s) <= 3)) return 'straight';      // 0, -6 et codes non gérés
    const a = Math.abs(x.delta || 0), side = (x.delta || s) > 0 ? 'right' : 'left';
    if (!x.delta) return (Math.abs(s) === 1 ? 'slight-' : Math.abs(s) === 3 ? 'sharp-' : 'turn-') + (s > 0 ? 'right' : 'left');
    if (a >= 160) return 'uturn';
    return (a < 40 ? 'slight-' : a < 125 ? 'turn-' : 'sharp-') + side;
  }
  const PHRASES = {
    'turn-right': 'tournez à droite', 'turn-left': 'tournez à gauche',
    'slight-right': 'tournez légèrement à droite', 'slight-left': 'tournez légèrement à gauche',
    'sharp-right': 'tournez fortement à droite', 'sharp-left': 'tournez fortement à gauche',
    'keep-right': 'serrez à droite', 'keep-left': 'serrez à gauche', uturn: 'faites demi-tour',
    'follow-right': 'suivez la route à droite', 'follow-left': 'suivez la route à gauche',
    straight: 'continuez tout droit', roundabout: 'au rond-point', flag: 'vous êtes arrivé à destination', stop: "vous êtes arrivé à l'étape",
  };
  const ord = n => n === 1 ? 'première' : n === 2 ? 'deuxième' : n === 3 ? 'troisième' : n === 4 ? 'quatrième' : n === 5 ? 'cinquième' : n + 'e';
  const kind = x => x.kind || kindOf(x);
  function icon(x) { return kind(x); }
  // pictogramme (contenu d'un <svg viewBox="0 0 24 24">) dessiné selon l'angle réel : trait fin coupé net, virage
  // arrondi, pointe triangulaire pleine. Même dessin que Picto.kt (Android) : modifier les deux ensemble.
  const f2 = v => Math.round(v * 100) / 100;
  const line = (d, o = '') => `<path d="${d}" stroke-width="2.1" stroke-linecap="butt"${o}/>`;
  const FULL = 'fill="#fff" stroke-width=".9" stroke-linejoin="round"', FADE = ' opacity=".4"';
  // valeurs intermédiaires d'un tableau [angle, …valeurs]
  function between(a, t) {
    const i = Math.max(1, t.findIndex(r => r[0] >= a)), k = (a - t[i - 1][0]) / (t[i][0] - t[i - 1][0]);
    return t[i].slice(1).map((v, j) => t[i - 1][j + 1] + (v - t[i - 1][j + 1]) * k);
  }
  function head(x, y, dir, L = 6.2, h = 3.9) {       // pointe en (x, y), dirigée selon dir (degrés, 0 = haut)
    const s = Math.sin(dir * RAD), c = -Math.cos(dir * RAD), bx = x - L * s, by = y - L * c;
    return `<path d="M${f2(x)} ${f2(y)}L${f2(bx - h * c)} ${f2(by + h * s)}L${f2(bx + h * c)} ${f2(by - h * s)}Z" ${FULL}/>`;
  }
  // tige depuis le bas, virage de deg degrés (droite +) arrondi au rayon r autour du coin (x, y), puis L jusqu'à la pointe
  function bend(x, y, deg, L, r, faded = false) {
    const s = Math.sin(deg * RAD), c = -Math.cos(deg * RAD), t = r * Math.tan(Math.abs(deg) / 2 * RAD), e = L - 5.8;
    return line(`M${f2(x)} 23V${f2(y + t)}${deg ? `A${f2(r)} ${f2(r)} 0 0 ${deg > 0 ? 1 : 0} ${f2(x + t * s)} ${f2(y + t * c)}` : ''}L${f2(x + e * s)} ${f2(y + e * c)}`, faded ? FADE : '')
      + (faded ? '' : head(x + L * s, y + L * c, deg));
  }
  // angle → hauteur du coin, longueur après le coin, rayon, décalage de la tige
  const BENDS = [[0, 14, 13, 6, 0], [30, 14, 14.2, 7, 3.2], [60, 12, 16.5, 4.5, 6], [90, 9, 18.2, 3.6, 7.8], [135, 4.4, 19.6, 2.6, 7], [150, 3.6, 19.4, 1.8, 5.6]];
  function arrow(deg) {
    const [y, L, r, dx] = between(Math.abs(deg), BENDS);
    return bend(12 - Math.sign(deg) * dx, y, deg, L, r);
  }
  // num : numéro de sortie écrit au centre de l'anneau (à réserver aux grandes tailles, illisible sous 40 px)
  function iconSvg(x, num = false) {
    const k = kind(x), d = x.delta || 0;
    if (k === 'flag') return line('M6 22V2.95') + `<path d="M5.4 3.4H18.6L15.8 8L18.6 12.6H5.4Z" ${FULL}/>`;
    if (k === 'stop') return '<path d="M12 22.4C12 22.4 4.8 15.8 4.8 9.4A7.2 7.2 0 0 1 19.2 9.4C19.2 15.8 12 22.4 12 22.4ZM12 6.6A2.8 2.8 0 1 0 12 12.2A2.8 2.8 0 1 0 12 6.6Z" fill="#fff" fill-rule="evenodd" stroke="none"/>';
    if (k === 'uturn') {
      const g = d > 0 || x.sign === 8 ? 1 : -1, b = 12 + g * 5.3;
      return line(`M${12 - g * 5.3} 23V8A5.3 5.3 0 0 ${g > 0 ? 1 : 0} ${b} 8V15.4`) + head(b, 21.2, 180);
    }
    if (k === 'keep-right' || k === 'keep-left') {      // l'autre voie, estompée
      const g = k === 'keep-right' ? 29 : -29;
      return bend(12, 16.4, -g, 20, 7, true) + bend(12, 16.4, g, 16.8, 7);
    }
    if (k === 'roundabout') {               // entrée par le bas, chemin parcouru en plein, reste de l'anneau estompé
      const e = clamp(d, -135, 135), s = Math.sin(e * RAD), c = -Math.cos(e * RAD);
      // l'anneau se décale à l'opposé de la sortie : la branche de sortie reste longue
      const r = 5.7, cx = 12 - 4.4 * s, cy = 12.5 - 2.6 * c, [L] = between(Math.abs(e), [[0, 14.2], [45, 15.6], [90, 15.2], [135, 15.2]]), fs = x.exit > 9 ? 6 : 7.6;
      return `<circle cx="${f2(cx)}" cy="${f2(cy)}" r="${r}" stroke-width="2.1"${FADE}/>`
        + line(`M${f2(cx)} 23.4V${f2(cy + r)}A${r} ${r} 0 ${e < 0 ? 1 : 0} 0 ${f2(cx + r * s)} ${f2(cy + r * c)}L${f2(cx + (L - 5) * s)} ${f2(cy + (L - 5) * c)}`)
        + head(cx + L * s, cy + L * c, e, 5.4, 3.5)
        + (num && x.exit ? `<text x="${f2(cx)}" y="${f2(cy + fs * .363)}" font-size="${fs}" font-weight="700" text-anchor="middle" fill="#fff" stroke="none">${x.exit}</text>` : '');
    }
    if (k === 'straight') return arrow(0);
    return arrow(clamp(d || ((k.includes('right') ? 1 : -1) * (k.startsWith('slight') ? 30 : k.startsWith('sharp') ? 135 : 90)), -150, 150));
  }
  // nom affiché : numéro de route et nom de rue ; vers : route rejointe plus loin, pas celle que l'on prend
  function road(x) { return { ref: x.ref || x.dref || '', vers: !x.ref && !!x.dref, name: x.street && x.street !== x.ref ? x.street : '' }; }
  // phrase (sans distance) : « tournez à droite sur la D 613 », « au rond-point, prenez la deuxième sortie »
  // future = true : phrase précédée d'une distance (« Dans 200 mètres, vous arriverez à destination »)
  function phrase(x, future = false) {
    if (future && x.sign === 4) return 'vous arriverez à destination';
    if (future && x.sign === 5) return "vous arriverez à l'étape";
    let p = x.num ? `prenez la sortie ${x.num}${x.sign < 0 ? ' à gauche' : ''}` : PHRASES[kind(x)] || PHRASES.straight;
    if (x.sign === 6) p += x.exit ? `, prenez la ${ord(x.exit)} sortie` : ', continuez';
    if (x.sign === 4 || x.sign === 5) return p;
    // « sur la D 613 », « sur l'A 13 », « sur Avenue de Caen »
    const r = road(x), ref = r.ref ? r.ref.split(/[;,]/)[0].trim().replace(/^([ADNEM])\s?(\d)/, '$1 $2') : '';
    const on = ref ? (/^[AE]\s/.test(ref) ? "l'" : 'la ') + ref : r.name;
    if (on) p += (x.sign === 6 || x.num || !x.ref && x.dref ? ' vers ' : ' sur ') + on;
    if (x.vers) return p + ', pour rejoindre ' + x.vers;                 // sortie vers un détour : elle se distingue à l'oreille
    if (x.dir) p += ', direction ' + x.dir.split(',')[0];
    else if (x.nom && !on) p += ', ' + x.nom;                            // nom de la sortie : dit seulement sans route ni direction
    return p;
  }
  // distance parlée : « 300 mètres », « 1,5 kilomètre »
  function sayDist(d) {
    if (d >= 950) { const k = Math.round(d / 100) / 10; return `${String(k).replace('.', ',')} kilomètre${k >= 2 ? 's' : ''}`; }
    return `${d >= 200 ? Math.round(d / 50) * 50 : Math.max(10, Math.round(d / 10) * 10)} mètres`;
  }
  // distance affichée : « 300 m », « 1,2 km », « 12 km »
  function fmtDist(d) {
    if (d >= 10000) return Math.round(d / 1000) + ' km';
    if (d >= 1000) return (Math.round(d / 100) / 10).toFixed(1).replace('.', ',') + ' km';
    if (d >= 300) return Math.round(d / 50) * 50 + ' m';
    return Math.max(0, Math.round(d / 10) * 10) + ' m';
  }

  /* --------------------------------- Voix --------------------------------- */
  // annonces avec la synthèse vocale du navigateur (voix française), selon le réglage :
  // 'tout' (toutes les consignes), 'alertes' (recalcul, étapes, arrivée), 'muet'
  // Appli Android : la WebView n'a pas de synthèse vocale ; les annonces passent par celle du téléphone (Voix.kt, LWVoix).
  const voice = {
    mode: 'tout', v: null,
    // à appeler dans un geste de l'utilisateur (« Démarrer ») : sinon iOS reste muet
    unlock() {
      const S = global.speechSynthesis; if (!S) return;
      try { const u = new SpeechSynthesisUtterance(' '); u.volume = 0; S.speak(u); } catch (e) {}
      const pick = () => { const L = S.getVoices(); this.v = L.find(x => /^fr[-_]FR/i.test(x.lang) && /google|amélie|thomas|audrey/i.test(x.name)) || L.find(x => /^fr/i.test(x.lang)) || null; };
      pick(); S.addEventListener?.('voiceschanged', pick);
    },
    say(text, alert = false) {
      const S = global.speechSynthesis, A = global.LWVoix;
      if (!A && !S || this.mode === 'muet' || (this.mode === 'alertes' && !alert)) return false;
      if (A) { A.dire(text); return true; }
      const u = new SpeechSynthesisUtterance(text);
      u.lang = 'fr-FR'; if (this.v) u.voice = this.v; u.rate = 1.03;
      S.cancel(); S.speak(u);
      return true;
    },
    stop() { if (global.LWVoix) global.LWVoix.taire(); else global.speechSynthesis?.cancel(); },
    /** Annonce en cours : les alertes attendent la fin d'une consigne plutôt que de la couper. */
    get speaking() { return global.LWVoix ? global.LWVoix.parle() : !!global.speechSynthesis?.speaking; },
    /** Ce qui empêche les annonces (appli Android), sinon ''. */
    get souci() { return global.LWVoix?.souci() || ''; },
  };

  /* --------------------------- Recalcul (serveur) --------------------------- */
  // Toujours en mode rapide (js/routage.js) : le serveur n'y accepte pas de cap au départ. Si le tracé part à l'opposé du
  // cap de la voiture, le départ a sans doute été accroché à la chaussée d'en face : on réessaie depuis un point décalé
  // vers la droite (15 puis 30 m), gardé s'il part dans le bon sens. Sinon le demi-tour est réel (rue à double sens).
  // Même règle dans l'appli Android : Api.depuis.
  const aContresens = (path, cap) => {
    const c = path.points.coordinates; let d = 0, i = 0;
    while (i < c.length - 1 && d < 40) { d += hav(c[i], c[i + 1]); i++; }
    return d >= 40 && angDiff(bearing(c[0], c[i]), cap) > 120;
  };
  // points : [[lon, lat], …] ; heading : cap au départ (degrés, null = libre) ; o : options du trajet
  async function route(points, heading, o = {}) {
    const calculer = (p0) => global.LW2.routage.calculer([p0, ...points.slice(1)].map(([lng, lat]) => ({ lng, lat })), o);
    const path = await calculer(points[0]);
    if (heading == null || !aContresens(path, heading)) return path;
    const [lon, lat] = points[0], a = (heading + 90) * RAD;
    for (const m of [15, 30]) {
      const p = await calculer([lon + m * Math.sin(a) / (111195 * Math.cos(lat * RAD)), lat + m * Math.cos(a) / 111195]).catch(() => null);
      if (p && !aContresens(p, heading)) return p;
    }
    return path;
  }

  /* ------------------------------ Simulation ------------------------------ */
  // fausse voiture qui roule le long du tracé : positions toutes les secondes, légèrement bruitées,
  // à la vitesse prévue par le serveur sur chaque portion.
  //   factor = nombre : vitesse multipliée partout (?sim=1, ?sim=4…)
  //   factor = { auto: true, fast: 20 } (?sim=auto, ?sim=auto40) : vitesse réelle autour des manœuvres
  //     (les ~25 s ou 300 m avant, 100 m après), accélérée ailleurs, sans jamais sauter une zone lente.
  // offRoad() la fait quitter la route quelques secondes pour tester le recalcul.
  class Sim {
    constructor(session, factor = 1) { this.S = session; this.f = factor; this.s = 0; this.off = 0; this.offDir = 0; this.t = null; this.cur = typeof factor === 'number' ? factor : 1; }
    // distance à parcourir pendant cette seconde, à la vitesse v
    advance(R, v) {
      if (typeof this.f === 'number') { this.cur = this.f; return v * this.f; }
      const real = R.ins.filter(x => x.sign !== 0 && x.sign !== -6);
      const nx = real.find(x => x.d > this.s + 1), pv = [...real].reverse().find(x => x.d <= this.s + 1);
      const slow = Math.max(300, v * 25);
      const toNext = nx ? nx.d - this.s : Infinity, since = pv ? this.s - pv.d : Infinity;
      if (toNext <= slow || since < 100) { this.cur = 1; this.step_ = v; return v; }
      // accélère et freine progressivement (×2,5 par seconde au plus ; moitié de la distance restante avant la zone lente)
      const d = Math.max(v, Math.min(v * this.f.fast, (this.step_ || v) * 2.5, (toNext - slow) / 2 + v));
      this.cur = Math.max(1, Math.round(d / v)); this.step_ = d;
      return Math.min(d, toNext - slow + v);
    }
    start() { this.t = setInterval(() => this.step(), 1000); this.step(); }
    stop() { clearInterval(this.t); }
    offRoad() { this.off = 40; }          // s'écarte ~40 s (jusqu'à ce qu'on demande le retour au tracé)
    step() {
      const S = this.S;
      // simPath (« ?sim=…&manque ») : la voiture suit la trace principale sans prendre les sorties vers les bornes
      if (S.o.simPath && !this.alt) this.alt = prepare(S.o.simPath, []);
      const R = this.alt || S.R; if (!R) return;
      if (S.rerouted) { this.s = 0; this.base = null; this.off = 0; S.rerouted = false; this.alt = null; S.o.simPath = null; }
      // à une borne (arrêt en cours) : la voiture attend « Je repars », immobile ; idem en pause (pastille « Simulation »)
      if (S.hold || this.paused) { const P = pointAt(R, this.s); S.fix({ lon: P.ll[0], lat: P.ll[1], acc: 5, speed: 0, heading: P.brg, t: Date.now(), sim: true }); return; }
      const P = pointAt(R, this.s), Q = pointAt(R, Math.min(R.total, this.s + 50));
      const v = clamp((Q.t - P.t) > 0 ? 50 / (Q.t - P.t) : 14, 4, 37);
      let ll = P.ll, h = P.brg;
      if (this.off > 0) {           // s'écarte vers la droite, perpendiculairement, puis s'arrête de bouger le long du tracé
        if (!this.base) { this.base = P.ll; this.baseBrg = (P.brg + 90) % 360; this.offDir = 0; }
        this.offDir++;
        const d = this.offDir * 25, k = this.baseBrg * RAD;
        ll = [this.base[0] + Math.sin(k) * d / (111195 * Math.cos(P.ll[1] * RAD)), this.base[1] + Math.cos(k) * d / 111195];
        h = this.baseBrg; this.off--;
      } else { this.s = Math.min(R.total, this.s + this.advance(R, v)); this.base = null; }
      const n = () => (Math.random() - .5) * 6 / 111195;
      S.fix({ lon: ll[0] + n(), lat: ll[1] + n(), acc: 5, speed: this.off > 0 ? 8 : v, heading: h, t: Date.now(), sim: true });
    }
  }

  // Position prolongée dans son sens depuis la dernière reçue (1,5 s au plus) : conduite sans trajet et hors du tracé
  function devant(f, v, cap, dt) {
    const k = cap * RAD, m = v * clamp(dt, 0, 1.5);
    return [f.lon + m * Math.sin(k) / (111195 * Math.cos(f.lat * RAD)), f.lat + m * Math.cos(k) / 111195];
  }

  /* -------------------------------- Session -------------------------------- */
  // Une navigation en cours. opts : { path, stops, routeOpts, sim (facteur ou 0) }
  // onState(st) à chaque position ; onEvent(type, data) : 'maneuver', 'say', 'reroute', 'rerouted',
  // 'reroutefail', 'stop' (étape atteinte), 'arrive', 'gps' (perdu / retrouvé), 'denied'
  class Session {
    constructor(opts) {
      this.o = opts; this.path = opts.path; this.R = prepare(opts.path, opts.stops);
      this.s = 0; this.sFix = 0; this.tFix = 0; this.v = 0; this.off = 0; this.onRoute = true;
      this.mi = -1; this.offN = 0; this.wrongN = 0; this.rerouting = false; this.lastReroute = 0;
      this.colle = true; this.cap = null;
      this.reached = 0; this.arrived = false; this.lastFix = null; this.gpsWeak = false;
      this.disp = { s: 0, brg: this.R.brg[0], ll: this.R.c[0] };
      this.onState = opts.onState || (() => {}); this.onEvent = opts.onEvent || (() => {});
    }
    start() {
      if (this.o.sim) { this.sim = new Sim(this, this.o.sim); this.sim.start(); }
      else if (navigator.geolocation) {
        this.watch = navigator.geolocation.watchPosition(p => this.fix({ lon: p.coords.longitude, lat: p.coords.latitude,
          acc: p.coords.accuracy, speed: p.coords.speed, heading: p.coords.heading, t: p.timestamp }),
          e => { if (e.code === 1) this.onEvent('denied'); }, { enableHighAccuracy: true, maximumAge: 0, timeout: 15000 });
      }
      // signal perdu : plus de position depuis 6 s (tunnel…) ; la flèche continue à la dernière vitesse
      this.gpsT = setInterval(() => {
        const weak = !this.lastFix || Date.now() - this.lastFix.t > 6000 || this.lastFix.acc > 40;
        if (weak !== this.gpsWeak) { this.gpsWeak = weak; this.onEvent('gps', weak); this.emit(); }
      }, 1000);
      this.update(true);
    }
    stop() {
      this.sim?.stop(); if (this.watch != null) navigator.geolocation.clearWatch(this.watch);
      clearInterval(this.gpsT); clearTimeout(this.rrT); voice.stop(); this.stopped = true;
    }
    // nouvelle position
    fix(f) {
      if (this.stopped || this.arrived) return;
      const prev = this.lastFix; this.lastFix = f;
      if (f.acc > 80 && prev && f.t - prev.t < 10000) return;            // trop imprécise : ignorée
      const p = [f.lon, f.lat], R = this.R;
      // Position impossible (plus de 300 m + 90 m/s depuis la précédente) : ignorée tant que la suivante ne la confirme pas.
      // Confirmée, c'est un vrai saut : on s'y place directement, en avant comme en arrière.
      const trop = (a, b) => !b.sim && hav([a.lon, a.lat], p) > 300 + 90 * Math.max(0, b.t - a.t) / 1000;
      let saut = false;
      if (prev && trop(prev, f)) {
        if (!this.doute || trop(this.doute, f)) { this.doute = f; this.lastFix = prev; return; }
        saut = true;
      }
      this.doute = null;
      const trou = prev && !f.sim && f.t - prev.t > 5000;               // GPS muet plus de 5 s : on se replace aussi directement, même en arrière
      let v = f.speed;
      if (v == null || isNaN(v)) v = prev ? hav([prev.lon, prev.lat], p) / Math.max(.5, (f.t - prev.t) / 1000) : 0;
      if (saut || (v > 90 && !f.sim)) v = this.v;                         // pas de vitesse absurde au compteur
      this.v = v * .6 + this.v * .4;
      // projection : un peu en arrière, loin en avant ; si rien de proche, sur tout le tracé
      // appareil sans cap : déduit du déplacement
      const hdg = this.v <= 3 ? null : f.heading != null && !isNaN(f.heading) ? f.heading
        : prev && !saut && hav([prev.lon, prev.lat], p) > 5 ? bearing([prev.lon, prev.lat], p) : null;
      const loin = this.sFix + Math.max(800, this.v * 40);
      // aller et retour d'un détour passent souvent par la même rue : l'arrêt suivant d'abord, la suite seulement si on n'est pas sur l'aller
      const bs = R.stops[this.reached]?.d, borne = bs > this.sFix && bs < loin ? bs : null;
      let m = project(R, p, this.sFix - 60, borne ?? loin, hdg);
      if (borne != null && (m.off > 30 || hdg != null && angDiff(hdg, R.brg[m.i]) > 100)) m = project(R, p, this.sFix - 60, loin, hdg);
      if (m.off > 60) { const g = project(R, p); if (g.off < m.off - 20) m = g; }
      // cap de la route réellement suivie (hors du tracé : flèche et caméra) ; à l'arrêt, le dernier connu
      if (f.heading != null && !isNaN(f.heading) && v > 1.5) this.cap = f.heading; else if (hdg != null) this.cap = hdg;
      this.off = m.off;
      const thr = Math.max(30, Math.min(f.acc || 10, 50) * 1.5);
      const wrong = this.v > 4 && f.heading != null && !isNaN(f.heading) && angDiff(f.heading, R.brg[m.i]) > 120;
      this.offN = m.off > thr ? this.offN + 1 : 0;
      this.wrongN = wrong && m.off < thr ? this.wrongN + 1 : 0;
      // Hors du tracé : croiser la route prévue (pont, tunnel, carrefour) n'est pas y revenir. Il faut trois positions de
      // suite dessus, dans son sens.
      if (this.lost === 'off') {
        const sens = hdg == null || angDiff(hdg, R.brg[m.i]) < 50;
        this.okN = m.off <= thr && sens ? (this.okN || 0) + 1 : 0;
        if (this.okN < 3) this.offN = Math.max(3, this.offN);
      } else this.okN = 0;
      this.onRoute = this.offN < 2;
      // flèche et caméra collées au tracé ; sinon (hors du tracé, ou à contresens dessus) elles suivent la position et le cap du GPS
      this.colle = this.onRoute && this.wrongN < 2 && !this.lost;
      const now = performance.now(), dtf = this.tFix ? (now - this.tFix) / 1000 : 0;
      // intervalle habituel entre deux positions (borne la prédiction)
      if (dtf > .2) this.period = clamp(this.period ? this.period * .7 + Math.min(dtf, 2.5) * .3 : Math.min(dtf, 2.5), .25, 2.5);
      if (this.onRoute) {
        const s1 = saut || trou ? m.s : Math.max(this.sFix - 30, m.s);
        // vitesse le long du tracé (sert à la prédiction) : déduite des positions successives, sinon vitesse GPS
        const vt = !saut && this.wasOn && dtf > .2 && dtf < 5 ? Math.max(0, (s1 - this.sFix) / dtf) : this.v;
        this.vTrack = this.vTrack == null || saut ? vt : this.vTrack * .4 + vt * .6;
        this.vLast = vt;          // dernière vitesse mesurée : borne la prédiction quand on ralentit
        // retour sur le tracé ou grand saut : raccord en douceur depuis la position affichée (0,4 s)
        if (this.colle && (!this.wasColle || Math.abs(s1 - this.disp.s) > 300)) { this.blend = { ll: this.disp.ll.slice(), t0: now }; this.disp.s = s1; }
        this.sFix = s1;
      }
      this.wasOn = this.onRoute; this.wasColle = this.colle; this.tFix = now;
      // revenu sur le tracé, dans le bon sens, pendant un recalcul dû à un écart : on l'abandonne
      // (pas pour un demi-tour ni pour un ajout / retrait d'étape)
      if (this.rerouting && this.rrWhy === 'off' && this.onRoute && !wrong && m.off < thr / 2) {
        this.rerouting = false; this.rrSeq = (this.rrSeq || 0) + 1; this.onEvent('rerouted', { cancelled: true });
      }
      // Jamais de recalcul automatique : hors du tracé (3 positions) ou à contresens (4 positions), on le signale
      // (événement 'lost') et l'interface propose un guidage de retour vers le tracé ; revenu dessus : 'found'
      // hold : arrêt prolongé (à une borne de recharge) : ni « Hors du tracé » ni « mauvais sens » (manœuvres de parking)
      const lost = this.hold ? null : this.offN >= 3 ? 'off' : this.wrongN >= 4 ? 'wrong' : null;
      if (lost && !this.lost) { this.lost = lost; voice.say(lost === 'off' ? 'Vous avez quitté le tracé' : 'Vous roulez dans le mauvais sens', true); this.onEvent('lost', lost); }
      else if (!lost && this.lost && this.offN === 0 && this.wrongN === 0) { this.lost = null; this.onEvent('found'); }
      this.update();
    }
    // prochaine consigne, annonces, étapes atteintes, arrivée
    update(first = false) {
      const R = this.R, s = this.sFix;
      // étapes atteintes (à 30 m près, sur le tracé)
      while (this.onRoute && this.reached < R.stops.length && s >= R.stops[this.reached].d - 30) {
        const st = R.stops[this.reached++];
        if (st.final) { this.arrived = true; voice.say('Vous êtes arrivé à destination' + (st.name ? ', ' + st.name : ''), true); this.onEvent('arrive', st); this.emit(); return; }
        voice.say(`Étape atteinte : ${st.name || ''}`, true); this.onEvent('stop', st);
      }
      // la consigne « étape » d'un arrêt déjà compté comme atteint (à 30 m près) ne s'affiche plus : sinon, dans les
      // derniers mètres, le bandeau montrait l'arrêt suivant (« 20 m · Arrivée »)
      const lastD = this.reached ? R.stops[this.reached - 1].d : -Infinity;
      let mi = R.ins.findIndex(x => x.out > s + 2 && x.sign !== -6 && !(x.sign === 5 && x.d <= lastD + 31));
      if (mi < 0) mi = R.ins.length - 1;
      const x = R.ins[mi];
      if (x && mi !== this.mi) { const firstOf = this.mi < 0; this.mi = mi; x.dStart = x.d - s; this.onEvent('maneuver', { x, first: firstOf }); }
      if (x && !this.rerouting && !this.lost && !this.hold) this.announce(x, x.d - s, first);
      this.emit();
    }
    announce(x, dd, first) {
      const v = Math.max(this.v, 8), nx = this.R.ins[x.k + 1];
      const farD = v > 25 ? 2000 : v > 15 ? 1000 : 500, midD = Math.max(150, v * 15), nowD = Math.max(30, v * 4.5);
      const chain = nx && nx.sign !== 4 && nx.d - x.out < 150 && x.sign !== 4 ? ', puis ' + phrase(nx) : '';
      const alert = x.sign === 4 || x.sign === 5;
      const say = (lvl, text) => { if (x.said[lvl]) return; x.said[lvl] = 1; x.said.any = 1; if (voice.say(text, alert)) this.onEvent('say', text); };
      if (first && dd > midD) return say('far', `Dans ${sayDist(dd)}, ${phrase(x, true)}`);
      if (dd <= nowD) return alert ? null : say('now', cap(phrase(x)) + chain);     // arrivée : annoncée à l'étape atteinte
      if (dd <= midD && x.dStart > midD * 1.2) return say('mid', `Dans ${sayDist(dd)}, ${phrase(x, true)}${chain}`);
      if (dd <= farD && x.dStart > farD * 1.1 && dd > midD * 1.5) return say('far', `Dans ${sayDist(dd)}, ${phrase(x, true)}`);
    }
    // état pour l'interface
    emit() {
      const R = this.R, s = this.sFix, P = pointAt(R, s), x = R.ins[this.mi] || null;
      const next = R.stops[this.reached] || R.stops[R.stops.length - 1];
      const dest = R.stops[R.stops.length - 1];
      const lim = R.speed.find(q => s >= q.d0 && s < q.d1);
      this.onState({
        s, x, dist: x ? Math.max(0, (s < x.d ? x.d : x.out) - s) : 0, ring: !!x && s >= x.d && x.out > x.d, after: x && R.ins[x.k + 1] && R.ins[x.k + 1].d - x.out < 150 && x.sign !== 4 ? R.ins[x.k + 1] : null,
        v: this.v, limit: lim ? lim.v : 0, sim: this.sim ? this.sim.cur : 0, onRoute: this.onRoute, colle: this.colle, rerouting: this.rerouting, lost: this.lost, off: this.off, gpsWeak: this.gpsWeak, arrived: this.arrived,
        next, nextT: Math.max(0, next.t - P.t), nextD: Math.max(0, next.d - s),
        destT: Math.max(0, dest.t - P.t), destD: Math.max(0, dest.d - s),
        stops: R.stops.slice(this.reached).map(q => ({ ...q, inT: Math.max(0, q.t - P.t), inD: Math.max(0, q.d - s) })),
      });
    }
    // Position affichée à chaque image (reprise de LaWatture, roadbook.html) :
    //  - sur le tracé : la flèche avance à la vitesse mesurée le long du tracé et se corrige en douceur (0,4 s)
    //    vers la position prédite depuis la dernière position reçue. Aucun retard ; jamais de recul visible
    //    (en avance, elle attend). Sans nouvelle position, la prédiction s'arrête après 2 s.
    //  - hors du tracé : comme en conduite sans trajet, position du GPS prolongée dans son sens, cap du GPS.
    //  - cap de la flèche et de la caméra 3D (D.brg = D.cam) : tangente au tracé. La flèche est fixe à l'écran et toujours
    //    dans l'axe de la route ; c'est la carte qui tourne dessous.
    display(dt) {
      const R = this.R, D = this.disp, f = this.lastFix, now = performance.now();
      const ease = tau => 1 - Math.exp(-dt / tau);
      if (D.cam == null) D.cam = D.brg;
      if (this.colle || !f) {
        // vitesse moyennée, mais jamais beaucoup plus que la dernière mesurée (freinage : pas d'avance à rattraper)
        const vt = this.arrived ? 0 : Math.max(0, Math.min(this.vTrack ?? this.v, (this.vLast ?? this.v) * 1.3 + 2)), since = this.tFix ? (now - this.tFix) / 1000 : 0;
        // prédiction limitée à un peu plus que l'intervalle habituel entre deux positions (2 s au plus)
        const horizon = Math.min(2, (this.period || 1) * 1.25);
        const pred = this.sFix + vt * Math.min(since, horizon);
        const adv = D.s + (since < horizon ? vt * dt : 0);
        let next = adv + (pred - adv) * ease(.4);
        if (next < D.s) next = D.s;
        D.s = clamp(next, 0, R.total);
        let ll = pointAt(R, D.s).ll;
        if (this.blend) {
          const b = (now - this.blend.t0) / 400;
          if (b >= 1) this.blend = null;
          else { const e = b * (2 - b), a = this.blend.ll; ll = [a[0] + (ll[0] - a[0]) * e, a[1] + (ll[1] - a[1]) * e]; }
        }
        D.ll = ll;
        const v = Math.max(this.v, 0);
        // un lissage court (raccords, nouveau tracé), compensé par la même avance
        D.brg = D.cam = angLerp(D.brg, tangent(R, D.s + vt * .1, clamp(v * .5, 6, 14)), ease(.1));
      } else {
        const w = devant(f, this.v, this.cap ?? D.brg, this.tFix ? (now - this.tFix) / 1000 : 0), e = ease(.4);
        D.ll = hav(D.ll, w) > 300 ? w : [D.ll[0] + (w[0] - D.ll[0]) * e, D.ll[1] + (w[1] - D.ll[1]) * e];
        if (this.cap != null) D.brg = angLerp(D.brg, this.cap, ease(.35));
        D.cam = D.brg;
      }
      return D;
    }
    remainingStops() { return this.R.stops.slice(this.reached); }
    // nouveau tracé qui part de la position actuelle (retour vers le tracé, recalcul demandé) ; stops : étapes restantes
    restart(path, stops) {
      this.path = path; this.R = prepare(path, stops);
      this.sFix = 0; this.disp.s = 0; this.blend = { ll: this.disp.ll.slice(), t0: performance.now() }; this.reached = 0; this.mi = -1;
      this.offN = 0; this.wrongN = 0; this.onRoute = true; this.colle = true; this.wasOn = false; this.wasColle = false; this.lost = null; this.rerouted = true;
    }
    // Nouveau tracé qui reprend exactement le tracé actuel jusqu'à la position (ajout ou retrait d'un détour de recharge) :
    // aucune requête, la position et les étapes déjà atteintes sont gardées. stops : toutes les étapes (atteintes comprises), avec ci.
    replace(path, stops) {
      const p = this.lastFix ? [this.lastFix.lon, this.lastFix.lat] : pointAt(this.R, this.sFix).ll;
      this.path = path; this.R = prepare(path, stops);
      const m = project(this.R, p, this.sFix - 300, this.sFix + 300), ds = m.s - this.sFix;
      this.sFix = m.s; this.disp.s = clamp(this.disp.s + ds, 0, this.R.total);
      this.mi = -1; this.offN = 0; this.wrongN = 0; this.lost = null; this.rerouted = false;
      this.update();
    }
    // recalcul depuis la position actuelle vers les étapes restantes (liste remplaçable : ajout / retrait d'étape)
    // why : 'off' (hors du tracé), 'wrong' (à contresens), 'user' (étapes ou options changées)
    async reroute(f = this.lastFix, stops = this.remainingStops(), why = 'user') {
      // pas encore de position : on part du point du tracé où l'on en est
      if (!f) { const P = pointAt(this.R, this.sFix); f = { lon: P.ll[0], lat: P.ll[1], heading: P.brg }; }
      if (!stops.length) return;
      this.rerouting = true; this.lastReroute = Date.now(); this.rrWhy = why;
      const seq = this.rrSeq = (this.rrSeq || 0) + 1;
      this.onEvent('reroute'); if (why !== 'user') voice.say("Recalcul de l'itinéraire", true);
      this.emit();
      try {
        const head = f.heading != null && !isNaN(f.heading) && this.v > 3 ? f.heading : null;
        const path = await route([[f.lon, f.lat], ...stops.map(q => [q.lon, q.lat])], head, this.o.routeOpts);
        if (seq !== this.rrSeq || this.stopped) return;
        this.restart(path, stops.map((q, j) => { const { ci, ea, eb, d0, d1, ...r } = q; return { ...r, wp: j + 1 }; }));
        this.rerouting = false;
        this.onEvent('rerouted', { path }); this.update(true);
      } catch (e) {
        if (seq !== this.rrSeq) return;
        this.rerouting = false; this.onEvent('reroutefail', { e, why }); this.emit();
        if (why !== 'user') this.rrT = setTimeout(() => { if (!this.onRoute && !this.stopped) this.reroute(undefined, undefined, why); }, 10000);
        else throw e;
      }
    }
  }
  const cap = t => t.charAt(0).toUpperCase() + t.slice(1);

  global.LW2.guidage = { prepare, tangent, arrowOf, zoomOf, zoomVitesse, pointAt, project, segAt, waypointIdx, phrase, icon, iconSvg, road, fmtDist, sayDist, route, voice, Session, hav, bearing, devant };
})(window);
