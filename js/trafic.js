/* ============================================================================
   trafic.js : ce que le site (js/app.js) et la carte de la voiture (android/…/assets/auto/carte.js) partagent
   pour l'info trafic Bison Futé : catégories, couleurs, libellés, panneaux dessinés, préparation de trafic.json.
   La lecture, le choix de ce qui est affiché et la mise en avant du trajet restent dans chaque appli.
   ========================================================================== */
(global => {
  'use strict';
  // événement « en cours » : bouchon, accident, obstacle, météo, ou fermeture de moins de LIVE_H heures ;
  // le reste (travaux, restrictions, fermetures longues) est « durable »
  const LIVE_H = 48, STALE_MS = 45 * 60 * 1000;
  const COL = { bouchon: '#e5322d', accident: '#c8102e', fermeture: '#8b1a1a', travaux: '#f08c00', obstacle: '#e5322d', meteo: '#2f7de1', restriction: '#7d8487' };
  const TXT = { bouchon: 'Bouchon', accident: 'Accident', fermeture: 'Route fermée', travaux: 'Travaux', obstacle: 'Obstacle', meteo: 'Conditions météo', restriction: 'Restriction' };
  const RANK = { accident: 6, fermeture: 5, bouchon: 4, obstacle: 3, meteo: 2, travaux: 1, restriction: 0 };
  // sous-types DATEX les plus courants, pour la bulle (les autres ne sont pas listés)
  const SUB = {
    queuingTraffic: 'File d\'attente', stationaryTraffic: 'Trafic à l\'arrêt', slowTraffic: 'Trafic ralenti', heavyTraffic: 'Trafic dense',
    laneClosures: 'Voie(s) fermée(s)', narrowLanes: 'Voies rétrécies', singleAlternateLineTraffic: 'Circulation alternée',
    roadClosed: 'Route fermée', carriagewayClosures: 'Chaussée fermée', closedPermanentlyForTheWinter: 'Fermée pour l\'hiver',
    noOvertaking: 'Interdiction de dépasser', doNotUseExit: 'Sortie fermée', doNotUseEntry: 'Entrée fermée', doNotUseSpecifiedLanesOrCarriageways: 'Voies à ne pas emprunter',
    weightRestrictionInOperation: 'Limitation de tonnage', contraflow: 'Basculement de chaussée', useOfHardShoulderAllowed: 'Bande d\'arrêt d\'urgence ouverte',
    roadworks: 'Travaux', repairWork: 'Réparations', maintenanceWork: 'Entretien', constructionWork: 'Chantier', roadMarkingWork: 'Marquage au sol',
    rockfalls: 'Chute de pierres', subsidence: 'Affaissement', flooding: 'Inondation', fallenTrees: 'Arbres tombés', landslips: 'Glissement de terrain',
    snowOnTheRoad: 'Neige sur la chaussée', ice: 'Verglas', blackIce: 'Verglas', fog: 'Brouillard', strongWinds: 'Vent fort',
    brokenDownVehicle: 'Véhicule en panne', vehicleOnFire: 'Véhicule en feu', abandonedVehicle: 'Véhicule abandonné', objectOnTheRoad: 'Objet sur la chaussée',
    animalsOnTheRoad: 'Animaux sur la chaussée', peopleOnRoadway: 'Piétons sur la chaussée', serviceAreaClosed: 'Aire de service fermée',
    demonstration: 'Manifestation', march: 'Défilé', goSlowOperation: 'Opération escargot', blockade: 'Blocage',
  };
  const subTxt = ty => SUB[String(ty || '').split('/')[1]] || '';
  const WORDS = { accident: ['accident', 'accidents'], fermeture: ['route fermée', 'routes fermées'], bouchon: ['bouchon', 'bouchons'],
    obstacle: ['obstacle', 'obstacles'], meteo: ['alerte météo', 'alertes météo'], travaux: ['zone de travaux', 'zones de travaux'] };

  // ----- pictogrammes : panneaux routiers dessinés une fois, deux fois la taille affichée -----
  function trCanvas(size) { const c = document.createElement('canvas'); c.width = c.height = size; return [c, c.getContext('2d')]; }
  function trTriangle(g, s, fill, border) {     // panneau de danger : triangle pointe en haut, bord rouge
    g.beginPath(); g.moveTo(s / 2, 3); g.lineTo(s - 3, s - 6); g.lineTo(3, s - 6); g.closePath();
    g.lineJoin = 'round'; g.lineWidth = 7; g.strokeStyle = '#ffffff'; g.stroke();   // liseré blanc pour détacher du fond
    g.fillStyle = fill; g.fill(); g.lineWidth = 4.5; g.strokeStyle = border; g.stroke();
  }
  function trCar(g, x, y, w) {                   // voiture de profil, x/y = coin bas gauche
    const h = w * .42;
    g.beginPath(); g.moveTo(x, y - h * .35); g.lineTo(x + w * .2, y - h * .45); g.lineTo(x + w * .32, y - h); g.lineTo(x + w * .72, y - h);
    g.lineTo(x + w * .86, y - h * .45); g.lineTo(x + w, y - h * .35); g.lineTo(x + w, y - h * .05); g.lineTo(x, y - h * .05); g.closePath(); g.fill();
    g.beginPath(); g.arc(x + w * .24, y, w * .1, 0, 7); g.arc(x + w * .76, y, w * .1, 0, 7); g.fill();
  }
  function trafficIcon(k, v) {
    const s = 56, [, g] = trCanvas(s), ink = '#1c1c1c';
    g.fillStyle = ink; g.strokeStyle = ink; g.lineCap = 'round';
    if (k === 'fermeture' || k === 'fermeture-off') {      // sens interdit (rouge) ; fermeture longue : grisée
      g.beginPath(); g.arc(s / 2, s / 2, s / 2 - 3, 0, 7); g.fillStyle = '#ffffff'; g.fill();
      g.beginPath(); g.arc(s / 2, s / 2, s / 2 - 5, 0, 7); g.fillStyle = k === 'fermeture' ? '#d0021b' : '#8a8f92'; g.fill();
      g.fillStyle = '#ffffff'; g.fillRect(s * .22, s * .43, s * .56, s * .14);
      return g.getImageData(0, 0, s, s);
    }
    if (k === 'restriction') {                    // panneau rond de prescription : vitesse limite, sinon « ! »
      g.beginPath(); g.arc(s / 2, s / 2, s / 2 - 3, 0, 7); g.fillStyle = '#ffffff'; g.fill();
      g.lineWidth = 6; g.strokeStyle = '#d0021b'; g.beginPath(); g.arc(s / 2, s / 2, s / 2 - 7, 0, 7); g.stroke();
      g.fillStyle = ink; g.textAlign = 'center'; g.textBaseline = 'middle';
      g.font = `700 ${v >= 100 ? 17 : 21}px Inter, sans-serif`; g.fillText(v ? String(v) : '!', s / 2, s / 2 + 1);
      return g.getImageData(0, 0, s, s);
    }
    // panneaux de danger ; travaux : fond jaune (signalisation temporaire)
    trTriangle(g, s, k === 'travaux' ? '#ffcc00' : '#ffffff', '#d0021b');
    g.fillStyle = ink; g.strokeStyle = ink;
    const cx = s / 2, by = s - 15;
    if (k === 'bouchon') { trCar(g, cx - 13, by - 9, 15); trCar(g, cx - 2, by - 1, 15); }
    else if (k === 'accident') {                  // deux voitures qui se heurtent
      g.save(); g.translate(cx - 4, by - 3); g.rotate(-.35); trCar(g, -12, 0, 13); g.restore();
      g.save(); g.translate(cx + 4, by - 3); g.rotate(.35); g.scale(-1, 1); trCar(g, -12, 0, 13); g.restore();
    } else if (k === 'travaux') {                 // ouvrier à la pelle
      g.beginPath(); g.arc(cx - 2, by - 17, 3.2, 0, 7); g.fill();
      g.lineWidth = 3.4; g.beginPath(); g.moveTo(cx - 3, by - 13); g.lineTo(cx - 6, by - 4); g.lineTo(cx - 10, by + 2);
      g.moveTo(cx - 6, by - 4); g.lineTo(cx - 2, by + 2); g.moveTo(cx - 4, by - 11); g.lineTo(cx + 6, by - 4); g.stroke();
      g.lineWidth = 2.2; g.beginPath(); g.moveTo(cx + 2, by - 9); g.lineTo(cx + 8, by + 1); g.stroke();
      g.beginPath(); g.moveTo(cx + 3, by + 2); g.lineTo(cx + 12, by + 2); g.lineTo(cx + 9, by - 2); g.closePath(); g.fill();
    } else if (k === 'meteo') {                   // flocon
      g.lineWidth = 2.6;
      for (let i = 0; i < 3; i++) { const a = i * Math.PI / 3; g.beginPath(); g.moveTo(cx - 9 * Math.cos(a), by - 7 - 9 * Math.sin(a)); g.lineTo(cx + 9 * Math.cos(a), by - 7 + 9 * Math.sin(a)); g.stroke(); }
    } else {                                      // obstacle et autres dangers : « ! »
      g.fillRect(cx - 2.6, by - 19, 5.2, 13); g.beginPath(); g.arc(cx, by - 1.5, 3, 0, 7); g.fill();
    }
    return g.getImageData(0, 0, s, s);
  }
  const TR_SPEEDS = [30, 50, 70, 80, 90, 110];
  const trImg = p => p.k === 'restriction' && TR_SPEEDS.includes(p.v) ? `tr-restriction-${p.v}` : p.k === 'fermeture' && !p.lv ? 'tr-fermeture-off' : `tr-${p.k}`;
  function addImages(map) {
    const add = (id, img) => { if (map.hasImage(id)) map.removeImage(id); map.addImage(id, img, { pixelRatio: 2 }); };
    for (const k of Object.keys(COL)) add(`tr-${k}`, trafficIcon(k));
    add('tr-fermeture-off', trafficIcon('fermeture-off'));
    for (const v of TR_SPEEDS) add(`tr-restriction-${v}`, trafficIcon('restriction', v));
  }

  // point au milieu d'une ligne (en longueur), pour y poser le panneau
  function midAlong(c) {
    const d = [0]; for (let i = 1; i < c.length; i++) d.push(d[i - 1] + Math.hypot(c[i][0] - c[i - 1][0], c[i][1] - c[i - 1][1]));
    const h = d[d.length - 1] / 2; let i = 1; while (i < c.length - 1 && d[i] < h) i++;
    const t = d[i] > d[i - 1] ? (h - d[i - 1]) / (d[i] - d[i - 1]) : 0;
    return [c[i - 1][0] + t * (c[i][0] - c[i - 1][0]), c[i - 1][1] + t * (c[i][1] - c[i - 1][1])];
  }
  // propriétés ajoutées à chaque entité de trafic.json : lv (1 en cours), rk (ordre d'affichage), img (panneau)
  function prep(p0, now = Date.now()) {
    const k = p0.k, recent = p0.deb && now - new Date(p0.deb) < LIVE_H * 3600e3;
    const lv = ['bouchon', 'accident', 'obstacle', 'meteo'].includes(k) || (k === 'fermeture' && recent) ? 1 : 0;
    const p = { ...p0, lv, rk: (RANK[k] ?? 0) + lv * 10 };
    p.img = trImg(p);
    return p;
  }

  global.LW2 = global.LW2 || {};
  global.LW2.trafic = { LIVE_H, STALE_MS, COL, TXT, RANK, SUB, WORDS, subTxt, icon: trafficIcon, SPEEDS: TR_SPEEDS, img: trImg, addImages, midAlong, prep };
})(window);
