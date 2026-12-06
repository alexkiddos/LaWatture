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
       → hors du tracé quelques secondes ou à contresens : recalcul depuis la position,
         avec le cap (headings) pour ne pas proposer un demi-tour sur l'autoroute.

   Entre deux positions (1 par seconde), la flèche avance le long du tracé à la vitesse
   mesurée : le mouvement reste fluide (display()).

   Aucune dépendance à la page : index.html fournit la carte et l'interface
   (session.onState / session.onEvent).
   ========================================================================== */
(function (global) {
  'use strict';
  global.LW2 = global.LW2 || {};
  const GH = 'https://api.lawatture.fr';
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
    // temps : chaque consigne couvre un intervalle de points, sa durée est répartie selon les longueurs
    const ins = (path.instructions || []).map((x, k) => ({ k, sign: x.sign, text: x.text || '', street: x.street_name || '',
      ref: x.street_ref || '', exit: x.exit_number || 0, a: x.interval[0], b: x.interval[1], time: x.time / 1000, dist: x.distance }));
    if (ins.length) {
      for (const x of ins) {
        const L = cum[x.b] - cum[x.a] || 1;
        for (let i = x.a + 1; i <= x.b; i++) tcum[i] = tcum[x.a] + x.time * (cum[i] - cum[x.a]) / L;
      }
    } else for (let i = 1; i < n; i++) tcum[i] = (path.time / 1000) * cum[i] / (cum[n - 1] || 1);
    // numéro de route (street_ref) au début de chaque consigne, s'il manque dans la consigne
    for (const [a, b, ref] of path.details?.street_ref || []) for (const x of ins) if (!x.ref && ref && x.a >= a && x.a < b) x.ref = ref;
    for (const x of ins) { x.d = cum[x.a]; x.said = {}; }
    // limitations de vitesse (si le serveur les donne : détail max_speed)
    const speed = (path.details?.max_speed || []).filter(([, , v]) => v > 0).map(([a, b, v]) => ({ d0: cum[a], d1: cum[b], v }));
    const wpi = waypointIdx(c, path.snapped_waypoints?.coordinates || [c[0], ...stops.map(s => [s.lon, s.lat])]);
    const st = stops.map(s => ({ ...s, d: cum[wpi[s.wp] ?? n - 1], t: tcum[wpi[s.wp] ?? n - 1] }));
    return { c, n, cum, tcum, brg, ins, speed, stops: st, total: cum[n - 1], time: tcum[n - 1] };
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

  // projection d'une position sur le tracé, entre les distances s0 et s1 (tout le tracé par défaut)
  function project(R, p, s0 = 0, s1 = Infinity) {
    const K = Math.cos(p[1] * RAD), M = 111195;
    const i0 = segAt(R, Math.max(0, s0)), i1 = Math.min(R.n - 2, segAt(R, Math.min(R.total, s1)) + 1);
    let best = { off: Infinity, s: 0, i: 0 };
    for (let i = i0; i <= i1; i++) {
      const a = R.c[i], b = R.c[i + 1];
      const ax = (a[0] - p[0]) * K * M, ay = (a[1] - p[1]) * M, bx = (b[0] - p[0]) * K * M, by = (b[1] - p[1]) * M;
      const dx = bx - ax, dy = by - ay, L2 = dx * dx + dy * dy;
      const t = L2 ? clamp(-(ax * dx + ay * dy) / L2, 0, 1) : 0;
      const off = Math.hypot(ax + dx * t, ay + dy * t);
      if (off < best.off) best = { off, s: R.cum[i] + (R.cum[i + 1] - R.cum[i]) * t, i };
    }
    return best;
  }

  /* ------------------------------ Consignes ------------------------------ */
  // pictogramme (symbole du sprite d'index.html) et phrase française pour un signe GraphHopper
  const SIGNS = {
    '-98': ['uturn', 'faites demi-tour'], '-8': ['uturn', 'faites demi-tour'], 8: ['uturn', 'faites demi-tour'],
    '-7': ['keep-left', 'serrez à gauche'], 7: ['keep-right', 'serrez à droite'],
    '-3': ['sharp-left', 'tournez fortement à gauche'], 3: ['sharp-right', 'tournez fortement à droite'],
    '-2': ['turn-left', 'tournez à gauche'], 2: ['turn-right', 'tournez à droite'],
    '-1': ['slight-left', 'tournez légèrement à gauche'], 1: ['slight-right', 'tournez légèrement à droite'],
    0: ['straight', 'continuez tout droit'], 6: ['roundabout', 'au rond-point'], '-6': ['straight', 'sortez du rond-point'],
    4: ['flag', 'vous êtes arrivé à destination'], 5: ['stop', "vous êtes arrivé à l'étape"],
  };
  const ord = n => n === 1 ? 'première' : n === 2 ? 'deuxième' : n === 3 ? 'troisième' : n === 4 ? 'quatrième' : n === 5 ? 'cinquième' : n + 'e';
  function icon(x) { return (SIGNS[x.sign] || SIGNS[0])[0]; }
  // nom affiché : numéro de route et nom de rue
  function road(x) { return { ref: x.ref || '', name: x.street && x.street !== x.ref ? x.street : '' }; }
  // phrase (sans distance) : « tournez à droite sur la D 613 », « au rond-point, prenez la deuxième sortie »
  // future = true : phrase précédée d'une distance (« Dans 200 mètres, vous arriverez à destination »)
  function phrase(x, future = false) {
    if (future && x.sign === 4) return 'vous arriverez à destination';
    if (future && x.sign === 5) return "vous arriverez à l'étape";
    let p = (SIGNS[x.sign] || SIGNS[0])[1];
    if (x.sign === 6) p += x.exit ? `, prenez la ${ord(x.exit)} sortie` : ', continuez';
    if (x.sign === 4 || x.sign === 5) return p;
    // « sur la D 613 », « sur l'A 13 », « sur Avenue de Caen »
    const r = road(x), ref = r.ref ? r.ref.split(/[;,]/)[0].trim().replace(/^([ADNEM])\s?(\d)/, '$1 $2') : '';
    const on = ref ? (/^[AE]\s/.test(ref) ? "l'" : 'la ') + ref : r.name;
    if (on) p += (x.sign === 6 ? ' vers ' : ' sur ') + on;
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
      const S = global.speechSynthesis;
      if (!S || this.mode === 'muet' || (this.mode === 'alertes' && !alert)) return false;
      const u = new SpeechSynthesisUtterance(text);
      u.lang = 'fr-FR'; if (this.v) u.voice = this.v; u.rate = 1.03;
      S.cancel(); S.speak(u);
      return true;
    },
    stop() { global.speechSynthesis?.cancel(); },
  };

  /* --------------------------- Recalcul (serveur) --------------------------- */
  // points : [[lon, lat], …] ; heading : cap au départ (degrés) ; o : options du trajet
  async function route(points, heading, o = {}) {
    const p = { points, profile: 'car', points_encoded: false, instructions: true, locale: 'fr', elevation: false,
      details: ['street_ref', 'toll', 'max_speed'], 'ch.disable': true };
    const priority = [];
    if (o.eviterPeages) priority.push({ if: 'toll == ALL', multiply_by: '0.1' });
    if (o.eviterAutoroutes) priority.push({ if: 'road_class == MOTORWAY', multiply_by: '0.1' });
    if (o.eviterFerries) priority.push({ if: 'road_environment == FERRY', multiply_by: '0' });
    if (priority.length) p.custom_model = { priority };
    const post = async q => { const r = await fetch(GH + '/route', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(q) });
      let d = {}; try { d = await r.json(); } catch (e) {} return { ok: r.ok && d.paths?.length, d }; };
    // cap au départ : évite le demi-tour (le serveur peut refuser les caps : on réessaie sans)
    let res = heading != null ? await post({ ...p, headings: [Math.round(heading), ...points.slice(1).map(() => 'NaN')], heading_penalty: 300 }) : { ok: false };
    if (!res.ok) res = await post(p);
    if (!res.ok) { const q = { ...p, details: ['street_ref', 'toll'] }; res = await post(q); }
    if (!res.ok) throw new Error(res.d?.message || 'Recalcul impossible');
    return res.d.paths[0];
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
      if (toNext <= slow || since < 100) { this.cur = 1; return v; }
      this.cur = this.f.fast;
      return Math.max(v, Math.min(v * this.f.fast, toNext - slow));     // s'arrête au début de la zone lente
    }
    start() { this.t = setInterval(() => this.step(), 1000); this.step(); }
    stop() { clearInterval(this.t); }
    offRoad() { this.off = 8; }
    step() {
      const S = this.S, R = S.R; if (!R) return;
      if (S.rerouted) { this.s = 0; this.base = null; S.rerouted = false; }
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

  /* -------------------------------- Session -------------------------------- */
  // Une navigation en cours. opts : { path, stops, routeOpts, sim (facteur ou 0) }
  // onState(st) à chaque position ; onEvent(type, data) : 'maneuver', 'say', 'reroute', 'rerouted',
  // 'reroutefail', 'stop' (étape atteinte), 'arrive', 'gps' (perdu / retrouvé), 'denied'
  class Session {
    constructor(opts) {
      this.o = opts; this.R = prepare(opts.path, opts.stops);
      this.s = 0; this.sFix = 0; this.tFix = 0; this.v = 0; this.off = 0; this.onRoute = true;
      this.mi = -1; this.offN = 0; this.wrongN = 0; this.rerouting = false; this.lastReroute = 0;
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
      let v = f.speed;
      if (v == null || isNaN(v)) v = prev ? hav([prev.lon, prev.lat], p) / Math.max(.5, (f.t - prev.t) / 1000) : 0;
      this.v = v * .6 + this.v * .4;
      // projection : un peu en arrière, loin en avant ; si rien de proche, sur tout le tracé
      let m = project(R, p, this.sFix - 60, this.sFix + Math.max(800, this.v * 40));
      if (m.off > 60) { const g = project(R, p); if (g.off < m.off - 20) m = g; }
      this.off = m.off;
      const thr = Math.max(30, Math.min(f.acc || 10, 50) * 1.5);
      const wrong = this.v > 4 && f.heading != null && !isNaN(f.heading) && angDiff(f.heading, R.brg[m.i]) > 120;
      this.offN = m.off > thr ? this.offN + 1 : 0;
      this.wrongN = wrong && m.off < thr ? this.wrongN + 1 : 0;
      this.onRoute = this.offN < 2;
      if (this.onRoute) {
        const now = performance.now(), dtf = this.tFix ? (now - this.tFix) / 1000 : 0, s1 = Math.max(this.sFix - 30, m.s);
        // avance le long du tracé par seconde (plus que la vitesse en simulation accélérée) : sert à la flèche fluide
        this.vMove = dtf > .2 && dtf < 5 ? Math.max(0, (s1 - this.sFix) / dtf) : this.v;
        this.sFix = s1; this.tFix = now;
      }
      // revenu sur le tracé, dans le bon sens, pendant un recalcul dû à un écart : on l'abandonne
      // (pas pour un demi-tour ni pour un ajout / retrait d'étape)
      if (this.rerouting && this.rrWhy === 'off' && this.onRoute && !wrong && m.off < thr / 2) {
        this.rerouting = false; this.rrSeq = (this.rrSeq || 0) + 1; this.onEvent('rerouted', { cancelled: true });
      }
      if ((this.offN >= 3 || this.wrongN >= 4) && !this.rerouting && Date.now() - this.lastReroute > 8000) this.reroute(f, undefined, this.offN >= 3 ? 'off' : 'wrong');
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
      let mi = R.ins.findIndex(x => x.d > s + 2 && x.sign !== -6);
      if (mi < 0) mi = R.ins.length - 1;
      const x = R.ins[mi];
      if (x && mi !== this.mi) { const firstOf = this.mi < 0; this.mi = mi; x.dStart = x.d - s; this.onEvent('maneuver', { x, first: firstOf }); }
      if (x && !this.rerouting) this.announce(x, x.d - s, first);
      this.emit();
    }
    announce(x, dd, first) {
      const v = Math.max(this.v, 8), nx = this.R.ins[x.k + 1];
      const farD = v > 25 ? 2000 : v > 15 ? 1000 : 500, midD = Math.max(150, v * 15), nowD = Math.max(30, v * 4.5);
      const chain = nx && nx.sign !== 4 && nx.d - x.d < 150 && x.sign !== 4 ? ', puis ' + phrase(nx) : '';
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
        s, x, dist: x ? Math.max(0, x.d - s) : 0, after: x && R.ins[x.k + 1] && R.ins[x.k + 1].d - x.d < 150 && x.sign !== 4 ? R.ins[x.k + 1] : null,
        v: this.v, limit: lim ? lim.v : 0, sim: this.sim ? this.sim.cur : 0, onRoute: this.onRoute, rerouting: this.rerouting, gpsWeak: this.gpsWeak, arrived: this.arrived,
        next, nextT: Math.max(0, next.t - P.t), nextD: Math.max(0, next.d - s),
        destT: Math.max(0, dest.t - P.t), destD: Math.max(0, dest.d - s),
        stops: R.stops.slice(this.reached).map(q => ({ ...q, inT: Math.max(0, q.t - P.t), inD: Math.max(0, q.d - s) })),
      });
    }
    // position affichée à l'image près (flèche fluide entre deux positions) et cap lissé
    display(dt) {
      const R = this.R, D = this.disp, f = this.lastFix;
      if (this.onRoute || !f) {
        const lag = Math.min(1.5, (performance.now() - this.tFix) / 1000), vm = Math.max(this.v, this.vMove || 0);
        const target = Math.min(R.total, this.sFix + (this.arrived ? 0 : vm * lag));
        D.s += (target - D.s) * Math.min(1, dt * 4);
        if (Math.abs(target - D.s) > Math.max(300, vm * 2)) D.s = target;
        const P = pointAt(R, D.s), A = pointAt(R, Math.min(R.total, D.s + 25));
        D.ll = P.ll; D.brg = angLerp(D.brg, bearing(P.ll, A.ll) || P.brg, Math.min(1, dt * 2));
      } else {
        D.ll = [D.ll[0] + (f.lon - D.ll[0]) * Math.min(1, dt * 3), D.ll[1] + (f.lat - D.ll[1]) * Math.min(1, dt * 3)];
        if (f.heading != null && !isNaN(f.heading) && this.v > 2) D.brg = angLerp(D.brg, f.heading, Math.min(1, dt * 2));
      }
      return D;
    }
    remainingStops() { return this.R.stops.slice(this.reached); }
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
        this.R = prepare(path, stops.map((q, j) => ({ ...q, wp: j + 1 })));
        this.sFix = 0; this.disp.s = 0; this.reached = 0; this.mi = -1; this.offN = 0; this.wrongN = 0; this.onRoute = true;
        this.rerouting = false; this.rerouted = true;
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

  global.LW2.guidage = { prepare, pointAt, project, phrase, icon, road, fmtDist, sayDist, route, voice, Session, hav, bearing };
})(window);
