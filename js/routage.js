/* ============================================================================
   routage.js — recherche d'adresses (Photon, BAN de la Géoplateforme IGN en repli) et calcul
   d'itinéraires GraphHopper (api.lawatture.fr), toujours en mode rapide (contraction hierarchies) :
   aucun réglage n'est envoyé avec la requête, seulement le nom d'un profil préparé sur le serveur,
   « car », « car_110 » ou « car_sans_peage ». Jamais de custom_model, ch.disable, headings ni pass_through :
   ils sortent du mode rapide (plusieurs secondes de calcul au lieu de quelques dizaines de ms).
   Issu de LaWatture_beta/js/routage.js ; LaWatture est autonome : ce fichier évolue ici seul.
   ========================================================================== */
(function (global) {
  'use strict';
  global.LW2 = global.LW2 || {};
  const GH = 'https://api.lawatture.fr';

  async function chercher(q, centre) {
    const c = centre || { lat: 46.6, lng: 2.4 };
    try {
      const r = await fetch(`https://photon.komoot.io/api/?q=${encodeURIComponent(q)}&bbox=-5.2,41.3,9.6,51.1&lat=${c.lat}&lon=${c.lng}&lang=fr&limit=7`);
      if (!r.ok) throw new Error('HTTP ' + r.status);
      const d = await r.json();
      return (d.features || []).map((f) => {
        const p = f.properties || {};
        let nom = p.name || p.street || '';
        if (p.housenumber && p.street && !p.name) nom = `${p.housenumber} ${p.street}`;
        const ville = p.city || p.town || p.village || '';
        return { nom: nom || ville, detail: [ville !== nom ? ville : '', p.postcode].filter(Boolean).join(' '),
          lat: f.geometry.coordinates[1], lng: f.geometry.coordinates[0] };
      });
    } catch (e) {
      const r = await fetch(`https://data.geopf.fr/geocodage/search?q=${encodeURIComponent(q)}&lat=${c.lat}&lon=${c.lng}&limit=7`);
      const d = await r.json();
      return (d.features || []).map((f) => ({ nom: f.properties.name || f.properties.label, detail: [f.properties.postcode, f.properties.city].filter(Boolean).join(' '),
        lat: f.geometry.coordinates[1], lng: f.geometry.coordinates[0] }));
    }
  }

  // points : [{lat, lng}] ; options : { eviterPeages, limite (km/h, 0 = aucune) }
  const DETAILS = ['street_ref', 'toll', 'max_speed', 'roundabout'];
  // Profil du serveur. À 110 km/h ou moins, la route est choisie pour cette vitesse (une 2×2 voies peut battre l'autoroute).
  // Pas de profil « 110 sans péage » : sans autoroute à péage, la limite change rarement la route.
  const profil = (o) => o.eviterPeages ? 'car_sans_peage' : o.limite > 0 && o.limite <= 110 ? 'car_110' : 'car';
  function charge(points, o, profile) {
    return {
      points: points.map((x) => [x.lng, x.lat]), profile, points_encoded: false,
      details: o.limite > 0 ? [...DETAILS, 'time'] : DETAILS, instructions: true, locale: 'fr', elevation: true,
    };
  }
  // Réseau qui décroche (en voiture surtout) ou serveur qui redémarre : 2 nouveaux essais, après 1 s puis 3 s, avant l'erreur.
  // Chaque essai a 12 s au plus (sans délai, une connexion bloquée attend parfois plus d'une minute).
  const ATTENTES = [1000, 3000];
  async function envoyer(payload) {
    for (let k = 0; ; k++) {
      const ctl = new AbortController(), t = setTimeout(() => ctl.abort(), 12000);
      try {
        const r = await fetch(GH + '/route', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(payload), signal: ctl.signal });
        if (![502, 503, 504].includes(r.status) || k >= ATTENTES.length) return r;
      } catch (e) {
        if (k >= ATTENTES.length) throw e;
      } finally { clearTimeout(t); }
      await new Promise((ok) => setTimeout(ok, ATTENTES[k]));
    }
  }
  async function post(payload) {
    const r = await envoyer(payload);
    let data = {};
    try { data = await r.json(); } catch (e) {}
    if (!r.ok && !(data && data.message)) data = { ...data, message: `réponse du serveur ${r.status}` };
    return { ok: r.ok, data };
  }
  const metres = (a, b) => {
    const k = Math.PI / 180, s = Math.sin((b[1] - a[1]) * k / 2) ** 2 + Math.cos(a[1] * k) * Math.cos(b[1] * k) * Math.sin((b[0] - a[0]) * k / 2) ** 2;
    return 12742e3 * Math.asin(Math.sqrt(s));
  };
  // Vitesse maximale : durées allongées là où le profil prévoit plus vite (120, 100 et 90 km/h, ou trajet sans péage),
  // d'après le détail « time » (durée de chaque portion). Corrige la durée totale et celle de chaque consigne.
  // Même calcul dans l'appli Android : Lecture.plafonner (Api.kt).
  function plafonner(path, limite) {
    const T = path.details && path.details.time;
    if (!T || !(limite > 0)) return path;
    const c = path.points.coordinates, ins = path.instructions || [];
    let k = 0, plus = 0;
    for (const [a, b, ms] of T) {
      let m = 0;
      for (let i = a; i < b; i++) m += metres(c[i], c[i + 1]);
      const d = m * 3600 / limite - ms;
      if (!(d > 0)) continue;
      while (k < ins.length - 1 && ins[k + 1].interval[0] <= a) k++;
      if (ins[k]) ins[k].time += d;
      plus += d;
    }
    path.time += plus;
    delete path.details.time;             // utile à ce calcul seulement
    return path;
  }
  async function chemins(points, o = {}, profile = profil(o)) {
    const { ok, data } = await post(charge(points, o, profile));
    // « car_110 » absent du serveur : profil « car », durées corrigées
    if (!ok && profile === 'car_110' && /does not exist/i.test(data.message)) return chemins(points, o, 'car');
    if (!ok || !data.paths || !data.paths.length) throw new Error((data && data.message) || "Impossible de calculer l'itinéraire.");
    return data.paths.map((x) => plafonner(x, o.limite));
  }
  const calculer = async (points, o) => (await chemins(points, o))[0];
  const aPeage = (path) => (path.details?.toll || []).some(([, , v]) => v && !/^no$/i.test(v));
  // Variantes : le plus rapide, et seulement s'il emprunte des péages, le trajet sans péage (une requête de plus).
  // Pas d'« autres couloirs » (alternative_route) : même en mode rapide, 15 à 30 s pour Lille → Marseille sur le serveur.
  // « Éviter les péages » : le seul tracé est calculé sans péage. Sans péage en échec : le plus rapide reste proposé.
  async function variantes(points, o = {}) {
    const rapide = await calculer(points, o), ok = [{ id: 'rapide', path: rapide }];
    if (!o.eviterPeages && aPeage(rapide)) {
      const eco = await calculer(points, { ...o, eviterPeages: true }).catch(() => null);
      if (eco) ok.push({ id: 'eco', path: eco });
    }
    return ok;
  }

  /* ----------------------- Tarifs des péages (CSV) ----------------------- */
  const norm = (s) => (s || '').toUpperCase().replace(/\s+/g, '');
  let tarifs = null;
  async function chargerTarifs() {
    if (tarifs) return tarifs;
    tarifs = new Map();
    try {
      const txt = await (await fetch('./synthese_par_route.csv')).text();
      const L = txt.trim().split('\n'), h = L[0].split(';').map((x) => x.trim());
      const iN = h.indexOf('numero_route'), iK = h.indexOf('cout_km'), iT = h.indexOf('cout_total'), iY = h.indexOf('type_tarif'), iO = h.indexOf('ouvrage_identifie');
      for (let i = 1; i < L.length; i++) {
        const c = L[i].split(';'), num = (c[iN] || '').trim();
        if (!num || num.includes('/')) continue;
        const coutKm = parseFloat(c[iK]), coutTotal = parseFloat(c[iT]);
        if (isNaN(coutKm)) continue;
        tarifs.set(norm(num), { coutKm, coutTotal: isNaN(coutTotal) ? 0 : coutTotal,
          forfait: (c[iY] || '').trim().toLowerCase() === 'forfait' && !isNaN(coutTotal), ouvrage: (c[iO] || '').trim() });
      }
    } catch (e) { /* sans tarifs : péages à 0 € */ }
    return tarifs;
  }
  const tarif = (ref) => (tarifs && tarifs.get(norm(ref))) || null;

  global.LW2.routage = { chercher, calculer, variantes, chargerTarifs, tarif, norm };
})(window);
