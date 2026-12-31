/* ============================================================================
   routage.js — recherche d'adresses (Photon, BAN de la Géoplateforme IGN en repli) et calcul
   d'itinéraires GraphHopper (api.lawatture.fr), toujours en mode rapide (contraction hierarchies) :
   aucun réglage n'est envoyé avec la requête, seulement le nom d'un profil préparé sur le serveur :
   « car » (recommandé), « car_equilibre », « car_court » (économe) ou « car_sans_peage ». Jamais de custom_model,
   ch.disable, headings, pass_through ni alternative_route : plusieurs secondes de calcul au lieu de quelques dizaines de ms.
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

  // points : [{lat, lng}] ; options : { eviterPeages, limite (km/h, 0 = aucune), profil (celui du trajet suivi, pour un recalcul) }
  const DETAILS = ['street_ref', 'toll', 'max_speed', 'roundabout', 'street_destination', 'road_class_link'];
  // Profil du serveur : l'option « Éviter les péages » passe avant le profil du trajet suivi. La vitesse maximale ne change
  // pas le profil : les durées sont corrigées ici (plafonner), et les variantes comparées après cette correction.
  const profil = (o) => o.eviterPeages ? 'car_sans_peage' : o.profil || 'car';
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
  // Panneaux que GraphHopper ne met pas dans la consigne, lus sur la route prise juste après (rien d'inventé) :
  //  - direction à la sortie d'un rond-point (l'anneau n'en a pas) ou juste après un virage ;
  //  - bretelle sans numéro ni nom, ou rond-point qui y mène : numéro de la route rejointe au bout, si aucune autre manœuvre
  //    ne vient avant. Placé dans street_destination_ref : affiché et dit « vers la N 104 ».
  // Même calcul dans l'appli Android : Lecture.panneaux (Api.kt).
  function panneaux(path) {
    const D = path.details, c = path.points.coordinates, ins = path.instructions || [];
    if (!D || !D.road_class_link) return path;
    const oui = (v) => v === true || v === 'true';
    const loin = (a, b, max) => { let m = 0; for (let i = a; i < b && m <= max; i++) m += metres(c[i], c[i + 1]); return m > max; };
    ins.forEach((x, k) => {
      if (!k || x.sign === 4 || x.sign === 5) return;
      const [a, b] = x.interval, anneau = x.sign === 6 && (D.roundabout || []).find(([u, w, v]) => oui(v) && u <= a + 1 && w > a);
      if (x.sign === 6 && !anneau) return;
      const s = anneau ? anneau[1] : a;
      if (!x.street_destination) {
        const q = (D.street_destination || []).find(([u, w, v]) => v && w > s && u < Math.max(b, s + 1));
        if (q && !loin(s, q[0], anneau ? 40 : 60)) x.street_destination = q[2];
      }
      if (x.street_ref || x.street_destination_ref || x.street_name) return;
      const lien = D.road_class_link.find(([u, w, v]) => oui(v) && u <= s && w > s), y = ins[k + 1];
      if (!lien || y && y.sign !== 4 && y.interval[0] < lien[1] || loin(s, lien[1], 2500)) return;
      const r = (D.street_ref || []).find(([, w, v]) => v && w > lien[1]);
      if (r && !loin(lien[1], r[0], 150)) x.street_destination_ref = r[2];
    });
    delete D.street_destination; delete D.road_class_link;             // utiles à ce calcul seulement
    return path;
  }
  async function chemins(points, o = {}, profile = profil(o)) {
    const { ok, data } = await post(charge(points, o, profile));
    // trajet suivi « Équilibré » ou « Économe » dont le profil manque sur le serveur : profil « car »
    if (!ok && !o.strict && (profile === 'car_equilibre' || profile === 'car_court') && /does not exist/i.test(data.message)) return chemins(points, o, 'car');
    if (!ok || !data.paths || !data.paths.length) throw new Error((data && data.message) || "Impossible de calculer l'itinéraire.");
    return data.paths.map((x) => Object.assign(panneaux(plafonner(x, o.limite)), { profil: profile }));     // profil gardé : il sert aux recalculs
  }
  const calculer = async (points, o) => (await chemins(points, o))[0];
  // longueur à péage d'un tracé (m)
  const metresPeage = (path) => (path.details?.toll || []).reduce((t, [a, b, v]) => {
    if (v && !/^no$/i.test(v)) for (let i = a; i < b; i++) t += metres(path.points.coordinates[i], path.points.coordinates[i + 1]);
    return t;
  }, 0);
  // Tri des variantes, sur les durées déjà corrigées de la vitesse maximale. Même règle dans l'appli Android : Lecture.trier.
  //  - la première est la recommandée : « car », sauf si une autre va plus vite de plus d'une minute (ex. 90 km/h au plus :
  //    la nationale peut battre l'autoroute) ;
  //  - une autre n'est gardée que si elle fait gagner, face à chacune des précédentes, des kilomètres (3 %, entre 1 et
  //    15 km) ou 30 km de péage, sans durer plus de 1,3 fois la recommandée ;
  //  - « sans péage » : gardée dès que la recommandée est payante, sauf si une autre est déjà gratuite et aussi rapide.
  const MINUTE = 60000;
  function trier(l) {
    const X = l.map((v) => ({ v, t: v.path.time, d: v.path.distance, p: metresPeage(v.path) })), car = X.find((x) => x.v.id === 'rapide') || X[0];
    if (!car) return [];
    const vite = X.reduce((m, x) => x.t < m.t ? x : m, car), tete = vite.t < car.t - MINUTE ? vite : car, r = [tete];
    for (const x of X.filter((y) => y !== tete).sort((a, b) => a.t - b.t)) {
      if (x.v.id === 'eco' ? tete.p > 0 && !r.some((y) => y.p < 1000 && y.t <= x.t + MINUTE)
        : x.t <= tete.t * 1.3 && r.every((y) => y.d - x.d >= Math.min(15000, Math.max(1000, y.d * .03)) || y.p - x.p >= 30000)) r.push(x);
    }
    return r.map((x) => x.v);
  }
  // Variantes : trois profils demandés en même temps (« car », « car_equilibre », « car_court »), puis le trajet sans péage
  // seulement si « car » emprunte des péages. Que des requêtes rapides, avec ou sans étapes : pas d'« autres couloirs »
  // (alternative_route), 4 à 13 s pour Lille → Marseille sur le serveur.
  // « Éviter les péages » : le seul tracé est calculé sans péage. Une variante en échec est ignorée, sauf « car ».
  async function variantes(points, o = {}) {
    if (o.eviterPeages) return [{ id: 'rapide', path: await calculer(points, o) }];
    const autre = (id, p) => calculer(points, { ...o, profil: p, strict: true }).then((path) => ({ id, path }), () => null);
    const [path, ...plus] = await Promise.all([calculer(points, { ...o, profil: 'car' }), autre('equilibre', 'car_equilibre'), autre('court', 'car_court')]);
    if (metresPeage(path) > 0) plus.push(await autre('eco', 'car_sans_peage'));
    return trier([{ id: 'rapide', path }, ...plus.filter(Boolean)]);
  }

  global.LW2.routage = { chercher, calculer, variantes, trier };
})(window);
