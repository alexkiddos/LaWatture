/* ============================================================================
   trafic.js : ce que le site (js/app.js) et la carte de la voiture (android/…/assets/auto/carte.js) partagent
   pour l'info trafic Bison Futé : catégories, couleurs, libellés, icônes, préparation de trafic.json.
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

  // ----- pictogrammes : une icône ronde par cas (assets/trafic/<cas>.png, 96 px), choisie par catégorie et sous-type -----
  // rouge : accident, panne, feu, objet, animal, eboulement ; bordeaux : fermee, sortie ; orange : bouchon, travaux, manif ;
  // bleu : neige, brouillard, vent, inondation ; gris (carte seulement) : voie, regle
  const ICONS = ['accident', 'panne', 'feu', 'objet', 'animal', 'eboulement', 'fermee', 'sortie', 'bouchon', 'travaux', 'manif',
    'neige', 'brouillard', 'vent', 'inondation', 'voie', 'regle'];
  const BY_SUB = {
    brokenDownVehicle: 'panne', abandonedVehicle: 'panne', vehicleOnFire: 'feu', animalsOnTheRoad: 'animal',
    objectOnTheRoad: 'objet', peopleOnRoadway: 'objet', rockfalls: 'eboulement', fallenTrees: 'eboulement', landslips: 'eboulement',
    subsidence: 'eboulement', flooding: 'inondation', snowOnTheRoad: 'neige', ice: 'neige', blackIce: 'neige', fog: 'brouillard',
    strongWinds: 'vent', demonstration: 'manif', march: 'manif', goSlowOperation: 'manif', blockade: 'manif',
    doNotUseExit: 'sortie', doNotUseEntry: 'sortie', serviceAreaClosed: 'sortie', noOvertaking: 'regle', weightRestrictionInOperation: 'regle',
  };
  const BY_K = { accident: 'accident', fermeture: 'fermee', bouchon: 'bouchon', travaux: 'travaux', obstacle: 'objet', meteo: 'neige', restriction: 'voie' };
  // cas d'un événement (k : catégorie, ty : « Type/sousType » DATEX)
  function iconKey(k, ty) {
    const sub = BY_SUB[String(ty || '').split('/')[1]];
    if (sub) {
      if (k === 'accident' || k === 'bouchon' || k === 'travaux') return BY_K[k];   // la catégorie l'emporte
      if (k === 'fermeture' && sub !== 'sortie') return 'fermee';
      if (k === 'restriction' && !['regle', 'manif', 'sortie'].includes(sub)) return 'voie';
      return sub;
    }
    return BY_K[k] || 'voie';
  }
  // libellé du cas (pastille, annonce) ; sinon celui de la catégorie
  const ICON_TXT = { panne: 'Véhicule en panne', feu: 'Véhicule en feu', objet: 'Obstacle', animal: 'Animal sur la route',
    eboulement: 'Éboulement', sortie: 'Sortie fermée', manif: 'Manifestation', neige: 'Neige ou verglas', brouillard: 'Brouillard',
    vent: 'Vent fort', inondation: 'Inondation', voie: 'Voie réduite', regle: 'Restriction' };
  const iconTxt = p => ICON_TXT[p.ic] || TXT[p.k] || 'Événement';
  const iconUrl = (key, base = '') => `${base}assets/trafic/${key}.png`;
  // images de la carte : 'tri-<cas>' (96 px, pixelRatio 2 : 48 px à icon-size 1) ; base : chemin vers la racine du site
  function addImages(map, base = '') {
    for (const key of ICONS) {
      const id = 'tri-' + key, img = new Image();
      img.crossOrigin = 'anonymous';             // copie de site servie par un autre hôte : image lisible par la carte
      img.onload = () => { try { if (map.hasImage(id)) map.removeImage(id); map.addImage(id, img, { pixelRatio: 2 }); } catch { /* style changé entre-temps */ } };
      img.src = iconUrl(key, base);
    }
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
    p.ic = iconKey(k, p0.ty); p.img = 'tri-' + p.ic;
    return p;
  }

  global.LW2 = global.LW2 || {};
  global.LW2.trafic = { LIVE_H, STALE_MS, COL, TXT, RANK, SUB, WORDS, subTxt, ICONS, iconKey, iconTxt, iconUrl, addImages, midAlong, prep };
})(window);
