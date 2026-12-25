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
test('variantes : le plus rapide, puis le sans péage seulement s\'il y a des péages', async ({ page }) => {
  let peage = true;
  const recues = await ouvrir(page, (q) => q.profile === 'car_sans_peage' ? [chemin([A, nord(1200)])] : [chemin([A, nord(990)], peage ? PEAGE : {})]);
  const ids = await page.evaluate((p) => window.LW2.routage.variantes(p, { limite: 120 }).then((l) => l.map((v) => v.id)), PTS);
  expect(ids).toEqual(['rapide', 'eco']);
  expect(recues.map((q) => q.profile)).toEqual(['car', 'car_sans_peage']);
  peage = false; recues.length = 0;
  const ids2 = await page.evaluate((p) => window.LW2.routage.variantes(p).then((l) => l.map((v) => v.id)), PTS);
  expect(ids2).toEqual(['rapide']);
  expect(recues.map((q) => q.profile)).toEqual(['car']);
  expect(recues.some((q) => q.algorithm)).toBe(false);     // plus d'« autres couloirs »
  rapides(recues);
});

test('profil selon la vitesse maximale et les péages', async ({ page }) => {
  const recues = await ouvrir(page, () => [chemin([A, nord(900)])]);
  const essais = [[{}, 'car'], [{ limite: 120 }, 'car'], [{ limite: 110 }, 'car_110'], [{ limite: 90 }, 'car_110'], [{ limite: 110, eviterPeages: true }, 'car_sans_peage']];
  for (const [o] of essais) await page.evaluate(([p, q]) => window.LW2.routage.calculer(p, q), [PTS, o]);
  expect(recues.map((q) => q.profile)).toEqual(essais.map((e) => e[1]));
  rapides(recues);
});

test('profil 110 absent du serveur : « car » avec les durées corrigées', async ({ page }) => {
  // 11 km à 132 km/h (300 s) : 360 s à 110
  await ouvrir(page, (q) => q.profile === 'car_110' ? { message: "The requested profile 'car_110' does not exist." }
    : [chemin([A, nord(11000)], { time: 300000, details: { time: [[0, 1, 300000]] } })]);
  const v = await page.evaluate((p) => window.LW2.routage.variantes(p, { limite: 110 }).then((l) => l.map((x) => [x.id, x.path.time])), PTS);
  expect(v[0][0]).toBe('rapide');
  expect(Math.abs(v[0][1] - 360000)).toBeLessThan(100);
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
