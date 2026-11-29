/* ============================================================================
   detour.js — détours et retour à la trace (Roadbook VE)

   La trace chargée reste la référence du voyage : elle n'est jamais modifiée.
   Un détour est un trajet temporaire calculé par GraphHopper, affiché en violet,
   qui part de la position actuelle et se termine TOUJOURS par un retour sur la
   trace, en avant (jamais en arrière). Dès que l'on roule de nouveau sur la
   trace, le détour s'efface et le guidage normal reprend.

   Trois façons d'en lancer un :
   - « ↪ Y aller » dans l'étiquette d'une station, appui long (ou clic droit)
     sur la carte, ou recherche d'une adresse / d'un commerce (bouton ↪) :
     phase « aller » → arrêt → « Reprendre la route » → phase « retour » ;
   - « Rejoindre la trace » (bouton ↪), ou automatiquement après 25 s hors de
     la trace en suivi GPS (sortie ratée, route barrée) : phase « retour ».

   Point de retour : 3 candidats sur la trace (+2, +5, +10 km après l'endroit
   où on l'a quittée) ; on garde celui qui donne la meilleure heure d'arrivée à
   un même point plus loin sur la trace (temps du retour + temps sur la trace).

   Sans réseau (GraphHopper injoignable) : flèche et distance à vol d'oiseau
   vers le point de retour (ou la destination), et bouton vers l'appli GPS.

   Batterie : l'énergie qu'il reste à rouler sur le détour (vitesses et relief
   du trajet GraphHopper), moins celle de la portion de trace court-circuitée,
   est retirée des prévisions de SoC (pendingKwh / pendingMs, utilisés par
   predictSoc et computePlan dans roadbook.html). Les stations choisies comme
   étapes reçoivent aussi leur vraie distance par la route depuis la trace.

   Chargé après le script principal de roadbook.html, dont il utilise les
   variables et fonctions globales (gpxPoints, positionKm, map, LW…).
   ========================================================================== */
(function () {
  'use strict';

  const GH_URL = 'https://api.lawatture.fr';
  const DETOUR_KEY = 'roadbook_detour';             // détour en cours (reprise après fermeture de l'app)
  const DETOUR_MAX_AGE_H = 3;
  const ROAD_DETOUR_KEY = 'roadbook_detours_route'; // distance réelle trace → station, par station-étape
  const OFF_TRACK_S = 25;                           // écart toléré avant retour auto / proposition
  const OFF_TRACK_KM = 0.08;                        // distance à la trace pour parler d'écart
  const REJOIN_CANDIDATES_KM = [2, 5, 10];
  const REJOIN_CONFIRM_KM = 0.15;                   // km roulés collé à la trace pour valider le retour
  const LEG_SNAP_KM = 0.05;                         // pointeur collé au trajet du détour en dessous
  const LEG_LEAVE_KM = 0.09;                        // hors du trajet du détour au-delà (recalcul)
  const REROUTE_AFTER_S = 20, REROUTE_MIN_GAP_S = 30;
  const ARRIVE_KM = 0.05;
  const STOP_LEAVE_KM = 0.15;                       // arrêt : en repartant au-delà, le retour se calcule seul
  const COLOR = '#9333EA';

  let REJOIN_MODE = 'auto';                         // 'auto' | 'ask' | 'off'
  let detour = null;
  let legSeq = 0;
  let busy = false;
  let offSince = null, prompting = false, dismissedUntil = 0;
  let prevViewMode = null;
  let lastRenderKm = -1, lastRenderMs = 0;
  let simLegKm = 0, simStopTicks = 0, simHandover = false;
  let lineLayer = null, crowLayer = null, targetMarker = null, rejoinMarker = null;
  let barMode = null;
  let legOpacity = 0.95;                            // bouton de transparence (roadbook.html : setTraceOpacity)                               // null | 'panel' | 'prompt' (hors détour)

  const now = () => Date.now();
  const crowKm = (a, b) => distanceHaversine(a.lat, a.lon, b.lat, b.lon);
  const posNow = () => (lastValidLat !== null && lastValidLng !== null) ? { lat: lastValidLat, lon: lastValidLng } : null;
  function tracePos() { const p = pointAtKm(positionKm || 0); return p ? { lat: p.lat, lon: p.lon } : null; }
  // Point de départ d'un calcul : position GPS en suivi (ou simulation), sinon le point de la trace au km affiché.
  const startPos = () => (isNavTracking() && posNow()) || tracePos();
  const esc = (t) => escapeHtml(t);

  /* ------------------------------ GraphHopper ------------------------------ */
  // Mêmes réglages que GeoRouter (vitesse max, éviter péages / grands axes) : le détour ressemble au trajet de base.
  function customModel() {
    let r = {};
    try { r = JSON.parse(localStorage.getItem('georouter_reglages') || '{}') || {}; } catch (e) {}
    const priority = [], speed = [];
    if (r.speedLimit && r.speedLimit !== 'none') speed.push({ if: 'true', limit_to: String(r.speedLimit) });
    if (r.avoidTolls) priority.push({ if: 'toll == ALL', multiply_by: '0.1' });
    if (r.avoidHighways) priority.push({ if: 'road_class == MOTORWAY', multiply_by: '0.1' });
    if (!priority.length && !speed.length) return null;
    return { priority: priority.length ? priority : undefined, speed: speed.length ? speed : undefined };
  }
  function elevationWanted() { try { return sessionStorage.getItem('georouter_elevation_off') !== '1'; } catch (e) { return true; } }

  async function post(payload) {
    const ctrl = new AbortController();
    const timer = setTimeout(() => ctrl.abort(), 12000);
    try {
      const r = await fetch(GH_URL + '/route', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(payload), signal: ctrl.signal });
      let data = null; try { data = await r.json(); } catch (e) {}
      return { ok: r.ok, data };
    } finally { clearTimeout(timer); }
  }

  // Trajet routier from → to ({lat, lon}), converti en « leg » : points (km, temps, altitude),
  // manœuvres (km le long du leg), énergie modèle cumulée.
  async function ghRoute(from, to) {
    if (!navigator.onLine) throw new Error('hors-ligne');
    const payload = { points: [[from.lon, from.lat], [to.lon, to.lat]], profile: 'car', points_encoded: false,
      instructions: true, locale: 'fr', elevation: elevationWanted() };
    const cm = customModel();
    if (cm) { payload.custom_model = cm; payload['ch.disable'] = true; }
    let { ok, data } = await post(payload);
    if (!ok && payload.elevation && /elevation/i.test((data && data.message) || '')) {
      try { sessionStorage.setItem('georouter_elevation_off', '1'); } catch (e) {}
      payload.elevation = false;
      ({ ok, data } = await post(payload));
    }
    if (!ok || !data || !data.paths || !data.paths.length) throw new Error((data && data.message) || 'itinéraire impossible');
    return buildLeg(data.paths[0]);
  }

  function buildLeg(path) {
    const coords = (path.points && path.points.coordinates) || [];
    const pts = [];
    let km = 0;
    coords.forEach((c, i) => {
      if (i) km += distanceHaversine(coords[i - 1][1], coords[i - 1][0], c[1], c[0]);
      pts.push({ lat: c[1], lon: c[0], km, ele: Number.isFinite(c[2]) ? c[2] : null, t: 0 });
    });
    const n = pts.length;
    // Temps : durée de chaque instruction répartie au prorata des km de son intervalle
    let t0 = 0;
    (path.instructions || []).forEach((st) => {
      const a = Math.max(0, Math.min(n - 1, st.interval ? st.interval[0] : 0)), b = Math.max(a, Math.min(n - 1, st.interval ? st.interval[1] : a));
      const span = pts[b].km - pts[a].km;
      for (let p = a; p <= b; p++) pts[p].t = t0 + (span > 0 ? (st.time || 0) * (pts[p].km - pts[a].km) / span : 0);
      t0 += st.time || 0;
    });
    for (let i = 1; i < n; i++) if (pts[i].t < pts[i - 1].t) pts[i].t = pts[i - 1].t;
    const maneuvers = (path.instructions || []).map((st, i, arr) => {
      const idx = Math.max(0, Math.min(n - 1, st.interval ? st.interval[0] : 0));
      return { instruction: st.text || 'Continuer', sign: st.sign, km: pts[idx] ? pts[idx].km : 0,
        lat: pts[idx] ? pts[idx].lat : 0, lon: pts[idx] ? pts[idx].lon : 0, isDepart: i === 0, isArrive: i === arr.length - 1 };
    });
    // Énergie modèle (facteur 1) : vitesse de chaque tronçon + relief, comme la trace (buildEnergyModel)
    const g = MASSE_KG * 9.81 / 3.6e6;
    const kwhCum = [0];
    for (let i = 1; i < n; i++) {
      const a = pts[i - 1], b = pts[i], dkm = b.km - a.km;
      const v = (b.t > a.t && dkm > 0) ? dkm / ((b.t - a.t) / 3600000) : DETOUR_KMH;
      let e = dkm * consoAtSpeed(v) / 100;
      if (a.ele !== null && b.ele !== null) { const dh = b.ele - a.ele; e += dh > 0 ? g * dh / DRIVE_EFF : g * dh * REGEN_EFF; }
      kwhCum.push(kwhCum[i - 1] + e);
    }
    return { id: ++legSeq, pts, maneuvers, kwhCum, distKm: n ? pts[n - 1].km : 0, timeMs: path.time || (n ? pts[n - 1].t : 0) };
  }

  /* ------------------------------ Géométrie du leg ------------------------------ */
  function legIdxAfter(leg, km) { let lo = 0, hi = leg.pts.length; while (lo < hi) { const m = (lo + hi) >> 1; if (leg.pts[m].km <= km) lo = m + 1; else hi = m; } return lo; }
  function legAt(leg, km, field) {
    const n = leg.pts.length; if (!n) return 0;
    if (km <= 0) return field === 'kwh' ? 0 : leg.pts[0][field];
    if (km >= leg.distKm) return field === 'kwh' ? leg.kwhCum[n - 1] : leg.pts[n - 1][field];
    const j = Math.max(1, Math.min(legIdxAfter(leg, km), n - 1)), a = leg.pts[j - 1], b = leg.pts[j], k = b.km > a.km ? (km - a.km) / (b.km - a.km) : 0;
    if (field === 'kwh') return leg.kwhCum[j - 1] + (leg.kwhCum[j] - leg.kwhCum[j - 1]) * k;
    return a[field] + (b[field] - a[field]) * k;
  }
  const legPoint = (leg, km) => ({ lat: legAt(leg, km, 'lat'), lon: legAt(leg, km, 'lon') });
  function legHeading(leg, km) {
    const a = legPoint(leg, km - 0.03), b = legPoint(leg, km + 0.08);
    return distanceHaversine(a.lat, a.lon, b.lat, b.lon) < 0.005 ? null : bearingDeg(a.lat, a.lon, b.lat, b.lon);
  }
  // Projection sur le leg, en privilégiant la suite (pas de retour en arrière sur une boucle)
  function locateOnLeg(leg, lat, lng, fromKm) {
    const pts = leg.pts, n = pts.length; if (n < 2) return null;
    const kLat = 111.195, kLon = kLat * Math.cos(lat * Math.PI / 180);
    const scan = (minKm) => {
      let best = null;
      for (let i = 0; i < n - 1; i++) {
        if (pts[i + 1].km < minKm) continue;
        const a = pts[i], b = pts[i + 1];
        const ax = (a.lon - lng) * kLon, ay = (a.lat - lat) * kLat, dx = (b.lon - a.lon) * kLon, dy = (b.lat - a.lat) * kLat, l2 = dx * dx + dy * dy;
        const t = l2 > 0 ? Math.max(0, Math.min(1, -(ax * dx + ay * dy) / l2)) : 0;
        const d = Math.hypot(ax + t * dx, ay + t * dy);
        if (!best || d < best.dist) best = { dist: d, km: a.km + (b.km - a.km) * t, lat: a.lat + (b.lat - a.lat) * t, lng: a.lon + (b.lon - a.lon) * t };
      }
      return best;
    };
    let best = scan(Math.max(0, (fromKm || 0) - 0.2));
    if (!best || best.dist > LEG_LEAVE_KM) { const all = scan(0); if (all && (!best || all.dist < best.dist)) best = all; }
    return best;
  }

  /* ------------------------------ Carte ------------------------------ */
  function pinHtml(txt, bg) {
    return `<div style="width:30px;height:30px;border-radius:50%;background:${bg};color:#fff;border:3px solid #fff;box-shadow:0 2px 6px rgba(0,0,0,.4);display:flex;align-items:center;justify-content:center;font:700 15px/1 'Space Grotesk',sans-serif;">${txt}</div>`;
  }
  function clearLayers() {
    [lineLayer, crowLayer, targetMarker, rejoinMarker].forEach((l) => { if (l && mapReady) map.removeLayer(l); });
    lineLayer = crowLayer = targetMarker = rejoinMarker = null;
  }
  function drawLayers() {
    if (!mapReady) return;
    clearLayers();
    if (!detour) return;
    if (detour.leg) {
      lineLayer = LW.polyline(detour.leg.pts.map((p) => [p.lat, p.lon]), { id: 'detour-leg', before: 'top', z: 450, color: COLOR, weight: 6, opacity: legOpacity, dashArray: [1.4, 1] }).addTo(map);
    }
    if (detour.target) {
      targetMarker = LW.marker([detour.target.lat, detour.target.lon], { html: pinHtml('↪', COLOR), anchor: 'center', zIndex: 1300 }).addTo(map);
    }
    if (detour.rejoin) {
      rejoinMarker = LW.marker([detour.rejoin.lat, detour.rejoin.lon], { html: pinHtml('↩', '#16a34a'), anchor: 'center', zIndex: 1300 }).addTo(map);
    }
    updateCrowLine();
  }
  // Sans réseau : trait pointillé à vol d'oiseau entre la position et le but
  function updateCrowLine() {
    if (!mapReady || !detour || !detour.offline) { if (crowLayer && mapReady) { map.removeLayer(crowLayer); crowLayer = null; } return; }
    const goal = currentGoal(), p = startPos();
    if (!goal || !p) return;
    const lls = [[p.lat, p.lon], [goal.lat, goal.lon]];
    if (!crowLayer) crowLayer = LW.polyline(lls, { id: 'detour-crow', before: 'top', z: 450, color: COLOR, weight: 3, opacity: 0.8, dashArray: [0.5, 2] }).addTo(map);
    else crowLayer.setLatLngs(lls);
  }
  function fitDetour() {
    if (!mapReady || !detour || isNavTracking()) return;
    const b = LW.latLngBounds();
    if (detour.leg) detour.leg.pts.forEach((p) => b.extend([p.lat, p.lon]));
    [detour.target, detour.rejoin, startPos()].forEach((p) => { if (p) b.extend([p.lat, p.lon]); });
    if (b.isValid()) map.fitBounds(b, FIT_BOUNDS_OPTIONS);
  }

  /* ------------------------------ État ------------------------------ */
  const currentGoal = () => detour && (detour.phase === 'go' ? detour.target : detour.phase === 'back' ? detour.rejoin : detour.target);

  function save() {
    try {
      if (!detour) { localStorage.removeItem(DETOUR_KEY); return; }
      const { phase, target, startKm, leg, rejoin, offline, backEstKm } = detour;
      localStorage.setItem(DETOUR_KEY, JSON.stringify({ traceKey: currentTraceKey, ts: now(), phase, target, startKm, leg, rejoin, offline, backEstKm }));
    } catch (e) { /* stockage plein : le détour ne survivra pas à une fermeture, sans gravité */ }
  }

  function setLeg(leg) {
    detour.leg = leg; detour.legKm = 0; detour.legOffSince = null; detour.lastRouteMs = now();
    simLegKm = 0; simHandover = false;
    resetVoiceGuidance();
  }

  function begin(state) {
    detour = Object.assign({ legKm: 0, rejoinAcc: null, lastRouteMs: 0 }, state);
    barMode = null; prompting = false; offSince = null;
    if (currentViewMode !== 'ROADBOOK') { prevViewMode = currentViewMode; setViewMode('ROADBOOK'); }
    else if (!prevViewMode) prevViewMode = 'ROADBOOK';
    if (mapReady) map.closePopup();
    updateTraceDisplay(positionKm || 0, null, true);   // pendant un détour, la trace reste entière
  }

  function end(reason, km) {
    if (!detour) return;
    const wasBack = detour.phase === 'back';
    detour = null;
    clearLayers(); save(); resetVoiceGuidance();
    simHandover = false;
    log('DÉTOUR', 'Détour terminé : ' + reason + '.');
    if (reason === 'trace rejointe' && wasBack) speak('Vous avez rejoint votre trace.');
    if (prevViewMode && prevViewMode !== currentViewMode) setViewMode(prevViewMode);
    prevViewMode = null;
    renderBar();
    if (typeof km === 'number') {
      if (isSimulating) simKm = km;   // la simulation repart du point où la trace a été rejointe
      document.getElementById('kmInput').value = Math.round(km);
      updateTraceDisplay(km);
      renderList(km);
    } else renderList();
    updateTraceDisplay(typeof km === 'number' ? km : (positionKm || 0), null, true);
  }

  /* ------------------------------ Lancer un détour ------------------------------ */
  async function toTarget(target) {
    if (!gpxPoints.length) { toast('Chargez d\'abord une trace.'); return; }
    if (busy) return;
    const from = startPos();
    if (!from) return;
    begin({ phase: 'go', target, startKm: positionKm || 0, leg: null, rejoin: null, offline: false });
    // Retour estimé (avant de le calculer vraiment) : distance de la destination à la trace × 1,3
    const lt = locateOnTrace(target.lat, target.lon);
    detour.backEstKm = lt ? lt.dist * 1.3 : 0;
    busy = true; renderBar();
    log('DÉTOUR', `Détour vers « ${target.name || 'point choisi'} » : calcul…`);
    try {
      const leg = await ghRoute(from, target);
      if (!detour) return;
      const last = leg.maneuvers[leg.maneuvers.length - 1], nm = target.name ? target.name.split(',')[0] : 'destination';
      if (last) { last.instruction = 'Arrivée : ' + nm; last.arriveText = 'Vous arrivez à ' + nm + '.'; last.arriveFar = 'vous arrivez à ' + nm + '.'; }
      setLeg(leg);
      log('DÉTOUR', `Aller : ${leg.distKm.toFixed(1)} km, ${formatDuration(leg.timeMs)}.`);
      if (VOICE_ON) speak(`Détour vers ${target.name || 'le point choisi'} : ${spokenDistance(leg.distKm)}.`);
    } catch (err) {
      if (!detour) return;
      detour.offline = true;
      log('DÉTOUR', 'Itinéraire du détour indisponible (' + err.message + ') : direction à vol d\'oiseau.', true);
    } finally { busy = false; }
    save(); drawLayers(); fitDetour(); renderBar(); renderList();
  }

  // Retour vers la trace depuis `from`, en avant de max(km actuel projeté, km de départ du détour).
  async function computeRejoin(from, why) {
    if (!detour || busy) return;
    busy = true; renderBar();
    const n = gpxPoints.length, endKm = gpxPoints[n - 1].km;
    const lt = locateOnTrace(from.lat, from.lon);
    const base = Math.max(detour.startKm || 0, lt ? lt.km : 0);
    let kms = REJOIN_CANDIDATES_KM.map((d) => Math.min(endKm, base + d));
    kms = kms.filter((k, i) => kms.indexOf(k) === i);
    const refKm = Math.max(...kms);
    log('DÉTOUR', `Retour vers la trace (${why}) : ${kms.length} points candidats, km ${kms.map((k) => k.toFixed(1)).join(' / ')}…`);
    const tries = await Promise.allSettled(kms.map((k) => { const p = pointAtKm(k); return ghRoute(from, { lat: p.lat, lon: p.lon }).then((leg) => ({ k, p, leg })); }));
    busy = false;
    if (!detour) return;
    const okTries = tries.filter((t) => t.status === 'fulfilled').map((t) => t.value);
    if (okTries.length) {
      okTries.forEach((c) => { c.score = c.leg.timeMs + travelMs(c.k, refKm); });
      okTries.sort((a, b) => a.score - b.score);
      const best = okTries[0];
      detour.phase = 'back'; detour.offline = false;
      detour.rejoin = { km: best.k, lat: best.p.lat, lon: best.p.lon };
      // Dernière manœuvre du retour : « rejoindre la trace » plutôt que « arrivée »
      const last = best.leg.maneuvers[best.leg.maneuvers.length - 1];
      if (last) { last.instruction = 'Rejoignez votre trace'; last.arriveText = 'Vous rejoignez votre trace.'; last.arriveFar = 'vous rejoignez votre trace.'; }
      setLeg(best.leg);
      log('DÉTOUR', `Retour choisi : km ${best.k.toFixed(1)} de la trace, ${best.leg.distKm.toFixed(1)} km, ${formatDuration(best.leg.timeMs)}`
        + (okTries.length > 1 ? ` (candidats : ${okTries.map((c) => 'km ' + c.k.toFixed(0) + ' → ' + formatDuration(c.score)).join(', ')})` : '') + '.');
      if (VOICE_ON) speak(`Retour vers votre trace : ${spokenDistance(best.leg.distKm)}.`);
    } else {
      const k = kms[0], p = pointAtKm(k);
      detour.phase = 'back'; detour.offline = true; detour.leg = null;
      detour.rejoin = { km: k, lat: p.lat, lon: p.lon };
      const err = tries.find((t) => t.status === 'rejected');
      log('DÉTOUR', 'Retour par la route indisponible (' + (err ? err.reason.message : '?') + ') : direction de la trace à vol d\'oiseau.', true);
    }
    save(); drawLayers(); fitDetour(); renderBar(); renderList();
  }

  function rejoin(why) {
    if (!gpxPoints.length) { toast('Chargez d\'abord une trace.'); return; }
    const from = startPos(); if (!from) return;
    if (!detour) begin({ phase: 'back', target: null, startKm: positionKm || 0, leg: null, rejoin: null, offline: false });
    computeRejoin(from, why || 'demandé');
  }

  // « Reprendre la route » après l'arrêt (ou automatiquement en repartant)
  function resume() {
    if (!detour) return;
    const from = (isNavTracking() && posNow()) || (detour.target ? { lat: detour.target.lat, lon: detour.target.lon } : startPos());
    computeRejoin(from, 'reprise après l\'arrêt');
  }

  /* ------------------------------ Suivi GPS ------------------------------ */
  // Appelé par updatePosition à chaque fix. Retourne null hors détour, sinon où dessiner le pointeur.
  function onFix(lat, lng, loc, tracking) {
    if (!detour) return null;
    const pos = { lat, lon: lng };
    let out = { lat, lng, heading: null, snapped: false };
    const leg = detour.leg;
    if (leg && !busy) {
      const ll = locateOnLeg(leg, lat, lng, detour.legKm);
      if (ll) {
        detour.legKm = ll.km;
        detour.legDist = ll.dist;
        if (ll.dist <= LEG_SNAP_KM) out = { lat: ll.lat, lng: ll.lng, heading: legHeading(leg, ll.km), snapped: true };
      }
    }
    // Retour sur la trace confirmé : collé à la trace sur REJOIN_CONFIRM_KM, en avant du point de départ
    if ((detour.phase === 'back' || (detour.phase === 'stop' && !detour.target)) && loc && navSnapped && loc.km >= (detour.startKm || 0) - 0.3) {
      if (!detour.rejoinAcc) detour.rejoinAcc = { km: loc.km };
      else if (loc.km - detour.rejoinAcc.km >= REJOIN_CONFIRM_KM) { end('trace rejointe', loc.km); return null; }
    } else if (detour) detour.rejoinAcc = null;
    if (!tracking) return out;
    // Arrivée à destination
    if (detour.phase === 'go' && detour.target) {
      const left = leg ? leg.distKm - detour.legKm : Infinity;
      if (left <= ARRIVE_KM || crowKm(pos, detour.target) <= ARRIVE_KM) {
        detour.phase = 'stop'; detour.stopMs = now(); simStopTicks = 0;
        log('DÉTOUR', `Arrivé à « ${detour.target.name || 'destination'} ».`);
        speak('Touchez Reprendre la route pour repartir vers votre trace.');
        save(); renderBar(); renderList();
      }
    } else if (detour.phase === 'stop' && detour.target && !busy && crowKm(pos, detour.target) > STOP_LEAVE_KM) {
      resume();   // on est reparti sans toucher le bouton : le retour se calcule seul
    }
    return out;
  }

  // Après chaque fix en détour (suivi actif) : voix, recalcul si on quitte le trajet, rafraîchissement de l'affichage
  function afterFix() {
    if (!detour) return;
    const leg = detour.leg;
    if (leg && (detour.phase === 'go' || detour.phase === 'back')) {
      voiceGuidance(detour.legKm, (detour.legDist || 0) <= LEG_SNAP_KM, leg.maneuvers, 'd' + leg.id + '-');
      // Hors du trajet du détour : recalcul (retour) ou nouvel aller
      if ((detour.legDist || 0) > LEG_LEAVE_KM && !isSimulating) {
        if (!detour.legOffSince) detour.legOffSince = now();
        else if (now() - detour.legOffSince > REROUTE_AFTER_S * 1000 && now() - detour.lastRouteMs > REROUTE_MIN_GAP_S * 1000 && !busy) {
          detour.lastRouteMs = now();
          const p = posNow();
          if (p && detour.phase === 'back') computeRejoin(p, 'nouvel écart');
          else if (p && detour.target) { const t = detour.target; ghRoute(p, t).then((l) => { if (detour && detour.phase === 'go') { setLeg(l); save(); drawLayers(); renderList(); log('DÉTOUR', 'Aller recalculé.'); } }).catch(() => {}); }
        }
      } else if (detour) detour.legOffSince = null;
    }
    if (detour && detour.offline && !busy && navigator.onLine && now() - (detour.lastRouteMs || 0) > 60000) {
      // Le réseau est revenu : on retente le calcul par la route
      detour.lastRouteMs = now();
      const p = posNow();
      if (p && detour.phase === 'back') computeRejoin(p, 'réseau revenu');
      else if (p && detour.phase === 'go' && detour.target) ghRoute(p, detour.target).then((l) => { if (detour && detour.phase === 'go') { detour.offline = false; setLeg(l); save(); drawLayers(); renderBar(); renderList(); } }).catch(() => {});
    }
    updateCrowLine();
    const k = detour ? (detour.legKm || 0) : 0;
    if (Math.abs(k - lastRenderKm) >= 0.03 || now() - lastRenderMs > 2000) { lastRenderKm = k; lastRenderMs = now(); renderBar(); renderList(); }
  }

  // Écart non prévu : après OFF_TRACK_S hors de la trace en suivi GPS, retour automatique ou proposé
  function watchOffTrack(loc, snapped) {
    if (detour || REJOIN_MODE === 'off' || isSimulating || busy) { offSince = null; return; }
    if (snapped || !loc || loc.dist < OFF_TRACK_KM) {
      offSince = null;
      if (prompting) { prompting = false; renderBar(); }
      return;
    }
    if (now() < dismissedUntil) return;
    if (!offSince) { offSince = now(); return; }
    if (now() - offSince < OFF_TRACK_S * 1000 || prompting) return;
    if (REJOIN_MODE === 'auto') { log('DÉTOUR', `Hors de la trace depuis ${OFF_TRACK_S} s : calcul du retour.`); rejoin('écart à la trace'); }
    else { prompting = true; renderBar(); speak('Vous avez quitté votre trace.'); }
  }

  /* ------------------------------ Simulation ------------------------------ */
  // Appelé à chaque pas de la simulation. Retourne true si le détour a pris la main sur ce pas.
  function simTick(stepKm) {
    if (!detour || simHandover) return false;
    if (busy) return true;                                  // calcul en cours : on attend sur place
    if (detour.phase === 'stop') {                          // arrêt simulé ≈ 2 s puis reprise
      if (++simStopTicks > 6) resume();
      return true;
    }
    const leg = detour.leg;
    if (leg) {
      simLegKm = Math.min(leg.distKm, simLegKm + stepKm);
      const p = legPoint(leg, simLegKm);
      updatePosition(p.lat, p.lon, null, simSpeedKmh / 3.6, 6);
      if (detour && detour.phase === 'back' && simLegKm >= leg.distKm) {
        simKm = detour.rejoin.km;                           // la simulation reprend sur la trace au point de retour
        simHandover = true;
      }
      return true;
    }
    if (detour.offline && detour.phase === 'go' && detour.target) {   // sans réseau : ligne droite vers la destination
      const p = posNow() || startPos(), d = crowKm(p, detour.target), f = d > 0 ? Math.min(1, stepKm / d) : 1;
      updatePosition(p.lat + (detour.target.lat - p.lat) * f, p.lon + (detour.target.lon - p.lon) * f, null, simSpeedKmh / 3.6, 6);
      return true;
    }
    if (detour.offline && detour.phase === 'back' && detour.rejoin) { simKm = detour.rejoin.km; simHandover = true; }
    return false;
  }

  /* ------------------------------ Énergie et temps restants ------------------------------ */
  function legLeft(field) {
    const leg = detour.leg;
    if (!leg) return null;
    return field === 'kwh' ? leg.kwhCum[leg.kwhCum.length - 1] - legAt(leg, detour.legKm || 0, 'kwh')
                           : Math.max(0, leg.timeMs - legAt(leg, detour.legKm || 0, 't'));
  }
  // kWh modèle (facteur 1) qu'il reste à rouler sur le détour, moins la portion de trace court-circuitée
  function pendingKwh() {
    if (!detour) return 0;
    const p = posNow() || startPos();
    const backEst = flatKwh(detour.backEstKm || 0);
    if (detour.phase === 'go') {
      const go = legLeft('kwh');
      return (go !== null ? go : flatKwh(detour.target && p ? crowKm(p, detour.target) * 1.3 : 0)) + backEst;
    }
    if (detour.phase === 'stop') return backEst;
    if (detour.phase === 'back' && detour.rejoin) {
      const back = legLeft('kwh');
      const skipped = traceKwh(detour.startKm || 0, Math.max(detour.startKm || 0, detour.rejoin.km));
      return (back !== null ? back : flatKwh(p ? crowKm(p, detour.rejoin) * 1.3 : 0)) - skipped;
    }
    return 0;
  }
  function pendingMs() {
    if (!detour) return 0;
    const backEst = (detour.backEstKm || 0) / DETOUR_KMH * 3600000;
    if (detour.phase === 'go') { const t = legLeft('t'); return (t !== null ? t : 0) + backEst; }
    if (detour.phase === 'stop') return backEst;
    if (detour.phase === 'back' && detour.rejoin) {
      const t = legLeft('t');
      return Math.max(0, (t !== null ? t : 0) - travelMs(detour.startKm || 0, Math.max(detour.startKm || 0, detour.rejoin.km)));
    }
    return 0;
  }

  /* ------------------------------ Étapes : détour réel par la route ------------------------------ */
  let roadQueue = [], roadBusy = false;
  function roadCache() { try { return JSON.parse(localStorage.getItem(ROAD_DETOUR_KEY) || '{}') || {}; } catch (e) { return {}; } }
  function applyStageDetours() {
    if (!Array.isArray(globalData)) return;
    const cache = roadCache();
    globalData.forEach((s) => {
      const sid = String(s.id), isStage = stageIds.has(sid);
      if (!isStage) {
        if (s.detourRoad) { s.detour = s.detourCrow; delete s.detourMs; delete s.detourRoad; }
        return;
      }
      const c = cache[sid];
      if (c && Math.abs(c.km - s.km) < 0.5) {
        if (!s.detourRoad) s.detourCrow = s.detour;
        s.detour = c.d; s.detourMs = c.ms; s.detourRoad = true;
      } else if (!roadQueue.includes(sid)) roadQueue.push(sid);
    });
    pumpRoad();
  }
  async function pumpRoad() {
    if (roadBusy || !roadQueue.length || !navigator.onLine) return;
    roadBusy = true;
    let changed = false;
    while (roadQueue.length) {
      const sid = roadQueue.shift(), s = getStation(sid);
      if (!s || !stageIds.has(sid)) continue;
      const p = pointAtKm(s.km);
      try {
        const leg = await ghRoute({ lat: p.lat, lon: p.lon }, { lat: s.lat, lon: s.lng });
        const cache = roadCache();
        delete cache[sid];
        cache[sid] = { km: Math.round(s.km * 10) / 10, d: Math.round(leg.distKm * 100) / 100, ms: Math.round(leg.timeMs) };
        const keys = Object.keys(cache); while (keys.length > 100) delete cache[keys.shift()];
        try { localStorage.setItem(ROAD_DETOUR_KEY, JSON.stringify(cache)); } catch (e) {}
        log('ÉTAPES', `Détour réel vers « ${s.op} » : ${leg.distKm.toFixed(1)} km par la route (${s.detour.toFixed(1)} km à vol d'oiseau).`);
        changed = true;
      } catch (err) { log('ÉTAPES', `Détour par la route indisponible pour « ${s.op} » : ${err.message}`, true); }
    }
    roadBusy = false;
    if (changed) { applyStageDetours(); renderList(); }
  }

  /* ------------------------------ Affichage ------------------------------ */
  function toast(msg) { log('DÉTOUR', msg, true); const b = document.getElementById('battStatus'); if (b) b.textContent = msg; }
  const btn = (label, onclick, cls) => `<button type="button" class="dz-btn${cls ? ' ' + cls : ''}" onclick="${onclick}">${label}</button>`;
  function compass(deg) { return ['nord', 'nord-est', 'est', 'sud-est', 'sud', 'sud-ouest', 'ouest', 'nord-ouest'][Math.round(((deg % 360) + 360) % 360 / 45) % 8]; }

  function offlineLine(goal) {
    const p = posNow() || startPos();
    if (!p || !goal) return '';
    const d = crowKm(p, goal), brg = bearingDeg(p.lat, p.lon, goal.lat, goal.lon);
    const rel = isNavTracking() ? brg - currentArrowRotation : brg - (mapReady ? map.getBearing() : 0);
    return `<span class="dz-arrow" style="transform:rotate(${rel.toFixed(0)}deg)">↑</span> ${formatDistKm(d)} à vol d'oiseau (${compass(brg)})`;
  }

  function renderBar() {
    const bar = document.getElementById('detourBar');
    if (!bar) return;
    let html = '';
    if (detour) {
      const leg = detour.leg, left = leg ? Math.max(0, leg.distKm - (detour.legKm || 0)) : null, leftMs = leg ? legLeft('t') : null;
      const nav = (g) => g ? `<a class="dz-btn" href="${buildGpsNavUrl(g.lat, g.lon)}" target="_blank" rel="noopener noreferrer">📍 GPS</a>` : '';
      if (busy) html = `<div class="dz-main"><b>${detour.phase === 'go' ? '↪ Détour' : '↩ Retour à la trace'}</b> · calcul de l'itinéraire…</div>` + btn('Annuler', 'LWDetour.cancel()');
      else if (detour.phase === 'go') {
        html = `<div class="dz-main"><b>↪ ${esc(detour.target.name || 'Détour')}</b><span>${detour.offline ? offlineLine(detour.target) : formatDistKm(left) + ' · ' + formatDuration(leftMs)}</span></div>`
          + (detour.offline ? nav(detour.target) : '') + btn('Reprendre la route', 'LWDetour.resume()', 'main') + btn('Annuler', 'LWDetour.cancel()');
      } else if (detour.phase === 'stop') {
        html = `<div class="dz-main"><b>📍 Arrivé : ${esc(detour.target ? detour.target.name || 'destination' : 'arrêt')}</b><span>Le retour vers la trace sera calculé au départ</span></div>`
          + btn('Reprendre la route', 'LWDetour.resume()', 'main') + btn('Annuler', 'LWDetour.cancel()');
      } else {
        const r = detour.rejoin;
        html = `<div class="dz-main"><b>↩ Retour à la trace${r ? ' · km ' + Math.round(r.km) : ''}</b><span>${detour.offline ? offlineLine(r) : formatDistKm(left) + ' · ' + formatDuration(leftMs)}</span></div>`
          + (detour.offline ? nav(r) : '') + btn('Annuler', 'LWDetour.cancel()');
      }
    } else if (prompting) {
      html = `<div class="dz-main"><b>Vous avez quitté la trace</b><span>Calculer un retour vers la trace, en avant ?</span></div>`
        + btn('Rejoindre la trace', "LWDetour.rejoin('écart à la trace')", 'main') + btn('Ignorer', 'LWDetour.dismissPrompt()');
    } else if (barMode === 'panel') {
      html = `<div class="dz-panel">
          <div class="dz-search"><input type="search" id="dzSearch" placeholder="Adresse, commerce, ville…" autocomplete="off" enterkeyhint="search">${btn('✕', 'LWDetour.closePanel()')}</div>
          <div id="dzSuggest" class="dz-suggest"></div>
          <div class="dz-row">${btn('↩ Rejoindre la trace', "LWDetour.rejoin('demandé')", 'main')}</div>
          <p class="dz-hint">Ou appui long sur la carte, ou « ↪ Y aller » dans l'étiquette d'une station. Après le détour, le retour se fait toujours vers la trace, en avant.</p>
        </div>`;
    }
    const wasPanel = !!bar.querySelector('#dzSearch');
    if (barMode === 'panel' && !detour && !prompting && wasPanel) return;   // ne pas effacer la saisie en cours
    bar.innerHTML = html;
    bar.hidden = !html;
    if (barMode === 'panel' && !detour && !prompting) setupSearch();
    const ctl = document.getElementById('detourCtlBtn');
    if (ctl) ctl.classList.toggle('active-mode', !!detour || barMode === 'panel');
    if (sheetState === 'low') setSheetState('low');
  }

  // Liste « Guidage » pendant un détour : instructions du détour à la place de celles de la trace
  function renderGuidance() {
    if (!detour) return false;
    const box = document.getElementById('stationsContainer');
    const leg = detour.leg;
    if (detour.phase === 'stop') {
      box.innerHTML = `<div class="station-card roadbook-next roadbook-far"><div class="op-title" style="color:var(--text)">Vous êtes arrivé.</div><div class="st-name">Touchez « Reprendre la route » : le chemin de retour vers la trace sera calculé depuis votre position.</div></div>`;
      return true;
    }
    if (busy || !leg) {
      const goal = currentGoal();
      box.innerHTML = `<div class="station-card roadbook-next roadbook-far"><div class="op-title" style="color:var(--text)">${busy ? 'Calcul de l\'itinéraire…' : 'Sans réseau : suivez la direction'}</div>${!busy && goal ? `<div class="st-name">${offlineLine(goal)}</div>` : ''}</div>`;
      return true;
    }
    const km = detour.legKm || 0;
    const list = leg.maneuvers.filter((m) => m.km >= km - 0.005);
    let html = `<div class="dz-guide-head">${detour.phase === 'go' ? '↪ Détour' : '↩ Retour à la trace'} · ${formatDistKm(leg.distKm - km)} · ${formatDuration(legLeft('t'))}</div>`;
    list.forEach((m, idx) => {
      const d = m.km - km, isNext = idx === 0;
      const urg = d <= 0.2 ? 'roadbook-near' : (d <= 1 ? 'roadbook-mid' : 'roadbook-far');
      const f = formatManeuverDistance(d);
      html += `<div class="station-card ${isNext ? 'roadbook-next ' + urg : 'roadbook-later'}" onclick="focusPoint(${+m.lat || 0}, ${+m.lon || 0}, 16)">
          <div class="station-main"><div class="nav-block nav-block-maneuver"><div class="maneuver-icon">${maneuverIconImg(m)}</div>
          <div class="pk-val-wrap"><span class="pk-val">${f.val}</span><span class="pk-unit">${f.unit}</span></div></div>
          <div class="info-block"><div class="op-title" style="color: var(--text);">${esc(m.instruction)}</div></div></div></div>`;
    });
    box.innerHTML = html;
    return true;
  }

  /* ------------------------------ Recherche d'un lieu ------------------------------ */
  function setupSearch() {
    const input = document.getElementById('dzSearch'), out = document.getElementById('dzSuggest');
    if (!input || input._dz) return;
    input._dz = true;
    setTimeout(() => input.focus(), 50);
    let timer = null, seq = 0;
    input.addEventListener('input', () => {
      clearTimeout(timer);
      const q = input.value.trim();
      if (q.length < 3) { out.innerHTML = ''; return; }
      timer = setTimeout(async () => {
        const my = ++seq, c = startPos() || { lat: 46.6, lon: 1.9 };
        let geo = 'photon';
        try { geo = (JSON.parse(localStorage.getItem('georouter_reglages') || '{}') || {}).geocoder || 'photon'; } catch (e) {}
        const url = geo === 'ban'
          ? `https://api-adresse.data.gouv.fr/search/?q=${encodeURIComponent(q)}&lat=${c.lat}&lon=${c.lon}&limit=6`
          : `https://photon.komoot.io/api/?q=${encodeURIComponent(q)}&lat=${c.lat}&lon=${c.lon}&lang=fr&limit=6`;
        try {
          const data = await (await fetch(url)).json();
          if (my !== seq) return;
          const feats = (data && data.features) || [];
          out.innerHTML = '';
          if (!feats.length) { out.innerHTML = '<div class="dz-sug-empty">Aucun résultat</div>'; return; }
          feats.forEach((f) => {
            const pr = f.properties || {}, [lon, lat] = f.geometry.coordinates;
            const name = pr.name || pr.label || pr.street || 'Lieu';
            const city = pr.city || pr.town || pr.village || '';
            const d = crowKm(c, { lat, lon });
            const div = document.createElement('div');
            div.className = 'dz-sug';
            div.innerHTML = `<b>${esc(name)}</b> <small>${esc(city)} · ${formatDistKm(d)}</small>`;
            div.onclick = () => { barMode = null; toTarget({ lat, lon, name: [name, city].filter(Boolean).join(', ') }); };
            out.appendChild(div);
          });
        } catch (e) { if (my === seq) out.innerHTML = '<div class="dz-sug-empty">Recherche indisponible (réseau ?)</div>'; }
      }, 300);
    });
  }

  /* ------------------------------ Appui long / clic droit sur la carte ------------------------------ */
  function offerAt(latlng) {
    if (!gpxPoints.length || !mapReady) return;
    const el = document.createElement('div');
    el.className = 'st-popup';
    el.innerHTML = `<div class="pp-op"><span class="pp-op-name">Point choisi</span></div><div class="pp-name">${latlng.lat.toFixed(5)}, ${latlng.lng.toFixed(5)}</div>`;
    const b = document.createElement('button');
    b.type = 'button'; b.className = 'pp-btn pp-btn-wide'; b.style.width = '100%'; b.style.marginTop = '6px';
    b.textContent = '↪ Détour ici, puis retour à la trace';
    b.onclick = (ev) => { ev.stopPropagation(); map.closePopup(); toTarget({ lat: latlng.lat, lon: latlng.lng, name: 'Point choisi sur la carte' }); };
    el.appendChild(b);
    LW.popup({ className: 'st-leaflet-popup', maxWidth: 220 }).setLatLng(latlng).setContent(el).openOn(map);
  }
  function installMapGestures() {
    if (!mapReady) return;
    map.on('contextmenu', (e) => offerAt(e.latlng));
    const c = map.getContainer();
    let t = null, start = null;
    const cancel = () => { clearTimeout(t); t = null; };
    c.addEventListener('touchstart', (e) => {
      cancel();
      if (e.touches.length !== 1) return;
      const r = c.getBoundingClientRect(), tt = e.touches[0];
      start = { x: tt.clientX, y: tt.clientY };
      if (tt.target.closest && tt.target.closest('.maplibregl-marker, .maplibregl-popup, .maplibregl-ctrl')) return;
      t = setTimeout(() => { t = null; offerAt(map.layerPointToLatLng({ x: start.x - r.left, y: start.y - r.top })); }, 650);
    }, { passive: true });
    c.addEventListener('touchmove', (e) => { if (t && e.touches[0] && Math.hypot(e.touches[0].clientX - start.x, e.touches[0].clientY - start.y) > 10) cancel(); }, { passive: true });
    c.addEventListener('touchend', cancel, { passive: true });
    c.addEventListener('touchcancel', cancel, { passive: true });
  }
  // Bouton ↪ dans les contrôles de la carte : ouvre le panneau (recherche, rejoindre la trace)
  function installControl() {
    if (!mapReady) return;
    // Petit écran : à droite, avec la simulation (la colonne de gauche est déjà pleine)
    map.addControl(LW.control(SMALL_SCREEN ? 'topright' : 'topleft', () => {
      const g = LW.el('div', 'maplibregl-ctrl-group');
      const b = LW.el('a', 'brouter-ctrl-btn', g);
      b.id = 'detourCtlBtn';
      b.title = 'Détour (lieu, commerce, station) ou retour à la trace';
      b.setAttribute('aria-label', b.title);
      b.innerHTML = '<svg viewBox="0 0 24 24" style="width:16px;height:16px;fill:none;stroke:currentColor;stroke-width:2.2;stroke-linecap:round;stroke-linejoin:round"><path d="M5 20V9a4 4 0 0 1 4-4h9"/><path d="m14 1 4 4-4 4"/></svg>';
      b.onclick = (e) => { e.stopPropagation(); togglePanel(); };
      return g;
    }));
  }
  function togglePanel() {
    if (detour) { if (sheetState === 'low' || sheetState === 'hidden') setSheetState('mid'); return; }
    barMode = barMode === 'panel' ? null : 'panel';
    renderBar();
    if (barMode === 'panel' && (sheetState === 'low' || sheetState === 'hidden')) setSheetState('mid');
  }

  /* ------------------------------ Réglage, chargement de trace ------------------------------ */
  function setRejoinMode(m) {
    REJOIN_MODE = ['auto', 'ask', 'off'].includes(m) ? m : 'auto';
    updateSegmentedActive('rejoinSegmented', 'rejoin', REJOIN_MODE);
    if (REJOIN_MODE === 'off' && prompting) { prompting = false; renderBar(); }
    sauvegarderReglages();
  }
  function onTraceLoaded() {
    clearLayers(); detour = null; prompting = false; offSince = null; barMode = null; prevViewMode = null;
    let s = null;
    try { s = JSON.parse(localStorage.getItem(DETOUR_KEY) || 'null'); } catch (e) {}
    if (s && s.traceKey === currentTraceKey && now() - (s.ts || 0) < DETOUR_MAX_AGE_H * 3600000 && s.phase) {
      detour = { phase: s.phase, target: s.target, startKm: s.startKm || 0, leg: s.leg, rejoin: s.rejoin, offline: !!s.offline,
                 backEstKm: s.backEstKm || 0, legKm: 0, rejoinAcc: null, lastRouteMs: 0 };
      if (detour.leg) { detour.leg.id = ++legSeq; legSeq = detour.leg.id; }
      prevViewMode = 'STATIONS';
      log('DÉTOUR', 'Détour en cours repris après la réouverture de l\'app.');
      setTimeout(() => { drawLayers(); setViewMode('ROADBOOK'); renderBar(); }, 0);
    } else {
      try { localStorage.removeItem(DETOUR_KEY); } catch (e) {}
      renderBar();
    }
  }

  // Réglage enregistré (lu ici : ce module est chargé après restaurerReglages)
  try { const r = JSON.parse(localStorage.getItem(REGLAGES_KEY) || '{}') || {}; if (['auto', 'ask', 'off'].includes(r.rejoin)) REJOIN_MODE = r.rejoin; } catch (e) {}
  updateSegmentedActive('rejoinSegmented', 'rejoin', REJOIN_MODE);
  installControl();
  installMapGestures();

  window.LWDetour = {
    onFix, afterFix, watchOffTrack, simTick, renderGuidance, pendingKwh, pendingMs, applyStageDetours, onTraceLoaded,
    frozenKm: () => (detour ? (detour.startKm || 0) : null),
    active: () => !!detour,
    state: () => detour,
    toTarget,
    toStationEl: (el) => { const s = getStation(el.dataset.sid); if (!s) return; if (mapReady) map.closePopup(); toTarget({ lat: s.lat, lon: s.lng, name: s.op + (s.nom ? ' · ' + s.nom : '') }); },
    rejoin, resume,
    cancel: () => { dismissedUntil = now() + 120000; end('annulé'); },
    dismissPrompt: () => { prompting = false; dismissedUntil = now() + 120000; renderBar(); },
    closePanel: () => { barMode = null; renderBar(); },
    setRejoinMode, getRejoinMode: () => REJOIN_MODE,
    setOpacity: (v) => { legOpacity = 0.95 * v; if (lineLayer) lineLayer.setStyle({ opacity: legOpacity }); },
  };
})();
