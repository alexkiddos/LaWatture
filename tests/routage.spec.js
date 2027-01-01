// Calcul d'itinéraire : toutes les requêtes doivent rester en mode rapide de GraphHopper (aucun réglage envoyé, seulement
// un nom de profil), et les corrections faites dans l'appli (vitesse maximale, cap au départ) doivent être justes.
import { test, expect } from '@playwright/test';
import { preparer } from './aide.js';

const A = [2, 48], M = 111195;                    // tracé vers le nord : 1° de latitude = 111 195 m
const nord = (m) => [A[0], A[1] + m / M];
const LENT = ['custom_model', 'ch.disable', 'headings', 'heading_penalty', 'pass_through'];

// page de l'appli, avec un serveur d'itinéraire simulé : repondre(requête) → chemins ou { message } ; renvoie les requêtes reçues
async function ouvrir(page, repondre) {
  const recues = [];
  await preparer(page);
  await page.route('https://api.lawatture.fr/**', (r) => {
    const q = JSON.parse(r.request().postData()), rep = repondre(q);
    recues.push(q);
    return r.fulfill({ status: rep.message ? 400 : 200, json: rep.message ? rep : { paths: rep }, headers: { 'access-control-allow-origin': '*' } });
  });
  await page.goto('index.html');
  await page.waitForFunction(() => window.LW2?.routage && window.LW2?.guidage);
  return recues;
}
const chemin = (coords, plus = {}) => ({ distance: 1000, time: 60000, points: { coordinates: coords }, instructions: [], details: {}, ...plus });
const rapides = (recues) => { for (const q of recues) for (const k of LENT) expect(q).not.toHaveProperty(k); };
const PTS = [{ lat: 48, lng: 2 }, { lat: 49, lng: 2 }];

const PEAGE = { details: { toll: [[0, 1, 'all']] } };
const TROIS = ['car', 'car_court', 'car_equilibre'];
const absent = (p) => ({ message: `The requested profile '${p}' does not exist.` });
// tracé droit vers le nord : km, minutes, km à péage au début
const trace = (km, min, peage = 0) => {
  const c = peage && peage < km ? [A, nord(peage * 1000), nord(km * 1000)] : [A, nord(km * 1000)];
  return chemin(c, { distance: km * 1000, time: min * 60000, details: peage ? { toll: [[0, 1, 'all']] } : {} });
};
const variantes = (page, o) => page.evaluate(([p, q]) => window.LW2.routage.variantes(p, q).then((l) => l.map((v) => [v.id, v.path.profil])), [PTS, o]);

test('variantes : trois profils à la fois, puis le sans péage seulement s\'il y a des péages', async ({ page }) => {
  let peage = 300;
  const T = { car: () => [trace(697, 402, peage)], car_equilibre: () => [trace(649, 411, peage && 203)], car_court: () => [trace(631, 427, peage && 203)], car_sans_peage: () => [trace(644, 513)] };
  const recues = await ouvrir(page, (q) => T[q.profile]());
  expect(await variantes(page, {})).toEqual([['rapide', 'car'], ['equilibre', 'car_equilibre'], ['court', 'car_court'], ['eco', 'car_sans_peage']]);
  expect(recues.slice(0, 3).map((q) => q.profile).sort()).toEqual(TROIS);
  expect(recues.slice(3).map((q) => q.profile)).toEqual(['car_sans_peage']);
  peage = 0; recues.length = 0;
  expect((await variantes(page, {})).map((v) => v[0])).toEqual(['rapide', 'equilibre', 'court']);
  expect(recues.map((q) => q.profile).sort()).toEqual(TROIS);
  expect(recues.some((q) => q.algorithm)).toBe(false);     // pas d'« autres couloirs »
  rapides(recues);
});

test('tri des variantes : seules celles qui font gagner des kilomètres ou du péage', async ({ page }) => {
  await ouvrir(page, () => [chemin([A, nord(900)])]);
  const trier = (l) => page.evaluate((x) => window.LW2.routage.trier(x.map(([id, path]) => ({ id, path }))).map((v) => v.id), l);
  // Paris : trois tracés presque identiques
  expect(await trier([['rapide', trace(360, 221, 153)], ['equilibre', trace(357, 222, 153)], ['court', trace(356.6, 221, 153)], ['eco', trace(349, 285)]])).toEqual(['rapide', 'eco']);
  // Annecy : 23 km et 53 km de péage en moins ; l'économe n'apporte rien de plus
  expect(await trier([['rapide', trace(917, 516, 648)], ['equilibre', trace(894, 518, 595)], ['court', trace(889, 518.2, 595)]])).toEqual(['rapide', 'equilibre']);
  // Lille : l'économe évite 113 km de péage, l'équilibré presque rien
  expect(await trier([['rapide', trace(514, 298, 309)], ['equilibre', trace(505, 299, 287)], ['court', trace(479, 322, 196)]])).toEqual(['rapide', 'court']);
  // sans péage inutile : l'économe est déjà gratuit et aussi rapide
  expect(await trier([['rapide', trace(200, 120, 80)], ['court', trace(180, 140)], ['eco', trace(181, 141)]])).toEqual(['rapide', 'court']);
  // beaucoup plus long : écarté ; plus rapide de moins d'une minute : « car » reste en tête
  expect(await trier([['rapide', trace(100, 60)], ['court', trace(80, 80)]])).toEqual(['rapide']);
  expect(await trier([['rapide', trace(100, 60)], ['court', trace(90, 59.5)]])).toEqual(['rapide', 'court']);
});

test('vitesse maximale : la recommandée est choisie après correction des durées', async ({ page }) => {
  // autoroute 120 km à 130 km/h, nationale 90 km à 80 km/h : à 90 km/h au plus, la nationale passe devant
  const T = { car: [120, 55.4], car_equilibre: [120, 55.4], car_court: [90, 67.5] };
  await ouvrir(page, (q) => { const [km, min] = T[q.profile], p = trace(km, min); p.details.time = [[0, 1, p.time]]; return [p]; });
  expect((await variantes(page, {})).map((v) => v[0])).toEqual(['rapide', 'court']);
  expect((await variantes(page, { limite: 90 })).map((v) => v[0])).toEqual(['court']);
});

test('profil : péages évités, puis profil du trajet suivi, sinon « car » ; la vitesse n\'y change rien', async ({ page }) => {
  const recues = await ouvrir(page, () => [chemin([A, nord(900)])]);
  const essais = [[{}, 'car'], [{ limite: 120 }, 'car'], [{ limite: 90 }, 'car'], [{ profil: 'car_court' }, 'car_court'], [{ profil: 'car_equilibre', limite: 110 }, 'car_equilibre'],
    [{ profil: 'car_sans_peage' }, 'car_sans_peage'], [{ profil: 'car_court', eviterPeages: true }, 'car_sans_peage']];
  for (const [o] of essais) await page.evaluate(([p, q]) => window.LW2.routage.calculer(p, q), [PTS, o]);
  expect(recues.map((q) => q.profile)).toEqual(essais.map((e) => e[1]));
  rapides(recues);
});

test('profils absents du serveur : variantes ignorées, recalcul avec « car », durées corrigées', async ({ page }) => {
  // 11 km à 132 km/h (300 s) : 360 s à 110
  await ouvrir(page, (q) => q.profile !== 'car' ? absent(q.profile) : [chemin([A, nord(11000)], { time: 300000, details: { time: [[0, 1, 300000]] } })]);
  const v = await page.evaluate((p) => window.LW2.routage.variantes(p, { limite: 110 }).then((l) => l.map((x) => [x.id, x.path.time])), PTS);
  expect(v).toHaveLength(1);
  expect(Math.abs(v[0][1] - 360000)).toBeLessThan(100);
  expect(await page.evaluate((p) => window.LW2.routage.calculer(p, { profil: 'car_court' }).then((x) => x.profil), PTS)).toBe('car');
});

test('éviter les péages : profil sans péage seulement', async ({ page }) => {
  const recues = await ouvrir(page, () => [chemin([A, nord(900)])]);
  await page.evaluate((p) => window.LW2.routage.variantes([...p, { lat: 49.5, lng: 2 }], { eviterPeages: true }), PTS);
  expect(recues).toHaveLength(1);
  expect(recues[0].profile).toBe('car_sans_peage');
  rapides(recues);
});

test('profil sans péage absent du serveur : le trajet le plus rapide reste proposé', async ({ page }) => {
  await ouvrir(page, (q) => q.profile === 'car' ? [chemin([A, nord(900)], PEAGE)] : { message: "The requested profile 'car_sans_peage' does not exist." });
  const r = await page.evaluate(async (p) => ({ ids: (await window.LW2.routage.variantes(p)).map((v) => v.id),
    erreur: await window.LW2.routage.variantes(p, { eviterPeages: true }).then(() => '', (e) => e.message) }), PTS);
  expect(r.ids).toEqual(['rapide']);
  expect(r.erreur).toContain('does not exist');
});

test('vitesse maximale : seules les portions plus rapides sont allongées', async ({ page }) => {
  // 1 km à 50 km/h (72 s), puis 11 km à 132 km/h (300 s) : plafonnés à 110, 11 km prennent 360 s
  await ouvrir(page, () => [chemin([A, nord(1000), nord(6500), nord(12000)], { time: 372000, instructions: [
    { sign: 0, interval: [0, 1], time: 72000 }, { sign: 2, interval: [1, 3], time: 300000 }, { sign: 4, interval: [3, 3], time: 0 }],
  details: { time: [[0, 1, 72000], [1, 2, 150000], [2, 3, 150000]] } })]);
  const p = await page.evaluate((q) => window.LW2.routage.calculer(q, { limite: 110 }), PTS);
  expect(Math.abs(p.time - 432000)).toBeLessThan(100);
  expect(p.instructions[0].time).toBe(72000);
  expect(Math.abs(p.instructions[1].time - 360000)).toBeLessThan(100);
  expect(p.instructions[2].time).toBe(0);
  expect(p.details.time).toBeUndefined();
});

test('recalcul : départ décalé à droite si le tracé part à l\'opposé du cap', async ({ page }) => {
  // voiture vers le nord ; accrochée à la chaussée d'en face (vers le sud) tant que le départ n'est pas décalé de 20 m à l'est
  const recues = await ouvrir(page, (q) => [chemin([q.points[0], [q.points[0][0], q.points[0][1] + (q.points[0][0] > A[0] + 20 / (M * Math.cos(48 * Math.PI / 180)) ? .01 : -.01)]])]);
  const aller = (cap) => page.evaluate(([a, c]) => window.LW2.guidage.route([a, [2, 49]], c, {}).then((p) => p.points.coordinates), [A, cap]);
  const c = await aller(0);
  expect(c[1][1]).toBeGreaterThan(c[0][1]);
  expect(recues).toHaveLength(3);
  await aller(180);                              // déjà dans le bon sens : une seule requête
  expect(recues).toHaveLength(4);
  await aller(null);                             // cap inconnu
  expect(recues).toHaveLength(5);
  rapides(recues);
});

test('réseau qui décroche : nouvel essai automatique, puis erreur après 3 échecs', async ({ page }) => {
  await preparer(page);
  let n = 0, panne = 2;
  await page.route('https://api.lawatture.fr/**', (r) => {
    n++;
    if (n <= panne) return n % 2 ? r.abort('internetdisconnected') : r.fulfill({ status: 503, body: 'redémarrage' });
    return r.fulfill({ json: { paths: [chemin([A, nord(900)])] }, headers: { 'access-control-allow-origin': '*' } });
  });
  await page.goto('index.html');
  await page.waitForFunction(() => window.LW2?.routage);
  // coupure puis serveur indisponible : le 3e essai aboutit
  const ok = await page.evaluate((p) => window.LW2.routage.calculer(p, {}).then(() => true, (e) => String(e)), PTS);
  expect(ok).toBe(true);
  expect(n).toBe(3);
  // panne durable : 3 essais en tout, puis l'erreur remonte
  n = 0; panne = 99;
  const err = await page.evaluate((p) => window.LW2.routage.calculer(p, {}).then(() => 'ok', () => 'erreur'), PTS);
  expect(err).toBe('erreur');
  expect(n).toBe(3);
});

// Rond-point (anneau 1-2), direction notée sur la route de sortie ; puis bretelle sans panneau (3-4) qui rejoint l'A 84. Même cas : RoutageTest.kt.
test('panneaux : direction après un rond-point, route rejointe au bout d\'une bretelle', async ({ page }) => {
  const ins = (sign, a, b, plus = {}) => ({ sign, interval: [a, b], time: 1000, street_name: '', street_ref: '', ...plus });
  const p = () => chemin([0, 500, 530, 1500, 1800, 5000].map(nord), { instructions: [ins(0, 0, 1), ins(6, 1, 3), ins(7, 3, 5), ins(4, 5, 5)],
    details: { roundabout: [[0, 1, false], [1, 2, true], [2, 5, false]], street_destination: [[0, 2, null], [2, 3, 'Toutes directions;Caen'], [3, 5, null]],
      road_class_link: [[0, 3, false], [3, 4, true], [4, 5, false]], street_ref: [[0, 4, null], [4, 5, 'A 84']] } });
  await ouvrir(page, () => [p()]);
  const lire = () => page.evaluate((q) => window.LW2.routage.calculer(q, {}).then((r) => { const R = window.LW2.guidage.prepare(r, [{ name: 'X', wp: 1 }]); return { d: Object.keys(r.details), l: R.ins.map((x) => window.LW2.guidage.phrase(x)) }; }), PTS);
  const r = await lire();
  expect(r.d).not.toContain('street_destination'); expect(r.d).not.toContain('road_class_link');
  expect(r.l[1]).toBe('au rond-point, continuez, direction Caen');
  expect(r.l[2]).toBe("serrez à droite vers l'A 84");
});

// Sortie numérotée, écrite par le serveur dans motorway_junction. Mêmes cas : RoutageTest.kt.
test('sorties : numéro, nom utile, route quittée masquée, fourche dans la bretelle', async ({ page }) => {
  await ouvrir(page, () => []);
  const r = await page.evaluate((c) => {
    const GD = window.LW2.guidage, lire = (sign, plus, ref = [], suite = {}) => {
      const ins = (s, a, b, p = {}) => ({ sign: s, interval: [a, b], time: 1000, ...p });
      const R = GD.prepare({ points: { coordinates: c }, time: 4000, details: { street_ref: ref },
        instructions: [ins(0, 0, 1), ins(sign, 1, 2, plus), ins(7, 2, 3, suite), ins(4, 3, 3)] }, [{ name: 'X', wp: 1 }]);
      return [GD.phrase(R.ins[1]), R.ins[1].nom, GD.road(R.ins[1]).ref, R.ins[2].num];
    };
    const J = 'Sortie 3a · Porte d’Angleterre';
    return [lire(7, { motorway_junction: 'Sortie 21 · Tours-Centre', street_destination: 'Tours-Centre;Amboise' }),
      lire(7, { motorway_junction: J, street_destination: 'Ouistreham', street_ref: 'N 814' }, [[0, 2, 'N 814']], { motorway_junction: J }),
      lire(-7, { motorway_junction: 'Sortie 8 · Bessin' }), lire(7, { motorway_junction: 'Sortie 40', street_destination_ref: 'N 174' }),
      lire(7, { motorway_junction: 'La Haie Tondue' }), lire(7, { motorway_junction: 'Sortie 16', street_ref: 'A 84' }, [[1, 2, 'A 84']])];
  }, [0, 1000, 2000, 5000].map(nord));
  expect(r).toEqual([['prenez la sortie 21, direction Tours-Centre', '', '', ''], ['prenez la sortie 3a, direction Ouistreham', 'Porte d’Angleterre', '', ''],
    ['prenez la sortie 8 à gauche, Bessin', 'Bessin', '', ''], ['prenez la sortie 40 vers la N 174', '', 'N 174', ''],
    ['serrez à droite, direction La Haie Tondue', '', '', ''], ["prenez la sortie 16 vers l'A 84", '', 'A 84', '']]);
});
