// Dénivelé : altitude des tracés GraphHopper (elevation: true), conso en montée et en descente, tracé enregistré.
// Le calcul d'itinéraire est simulé : ligne droite Paris → Rouen qui monte de 0 à 600 m puis redescend.
import { test, expect } from '@playwright/test';
import { preparer } from './aide.js';

test.describe.configure({ timeout: 150_000 });

const N = 400, A = [2.3522, 48.8566], B = [1.0993, 49.4431], HAUT = 600;
const z = (i) => (i <= N / 2 ? HAUT * i / (N / 2) : HAUT * (N - i) / (N / 2));
const C = Array.from({ length: N + 1 }, (_, i) => [A[0] + (B[0] - A[0]) * i / N, A[1] + (B[1] - A[1]) * i / N, z(i)]);
const km = (a, b) => Math.hypot((b[0] - a[0]) * 73, (b[1] - a[1]) * 111.2);
function chemin() {
  const d = km(A, B) * 1000;
  return { distance: d, time: d * 48, ascend: HAUT, descend: HAUT, points: { type: 'LineString', coordinates: C },
    snapped_waypoints: { type: 'LineString', coordinates: [C[0], C[N]] },
    instructions: [{ sign: 0, text: 'Continuez', street_name: 'A 13', interval: [0, N], distance: d, time: d * 48 },
      { sign: 4, text: 'Arrivée', street_name: '', interval: [N, N], distance: 0, time: 0 }],
    details: { toll: [[0, N, 'no']], street_ref: [[0, N, 'A 13']], road_class: [], max_speed: [] } };
}

test('dénivelé : montée comptée, descente récupérée, gardé dans le tracé enregistré', async ({ page }) => {
  const erreurs = await preparer(page);
  await page.route('https://api.lawatture.fr/**', (r) => r.fulfill({ json: { paths: [chemin()] }, headers: { 'access-control-allow-origin': '*', 'access-control-allow-headers': '*' } }));
  await page.addInitScript((pts) => {
    localStorage.setItem('ve:mode', '"ev"');
    if (!sessionStorage.getItem('test')) {
      sessionStorage.setItem('test', '1');
      sessionStorage.setItem('ve:reload', JSON.stringify({ pts, ch: [], planned: true, ok: true }));
    }
  }, [{ name: 'Paris', lon: A[0], lat: A[1] }, { name: 'Rouen', lon: B[0], lat: B[1] }]);
  await page.goto('index.html?sim=1');
  await page.locator('#btnVehOk').click({ timeout: 30_000 });
  await expect(page.locator('#plCar')).toContainText(`+${HAUT} m`, { timeout: 30_000 });

  const r = await page.evaluate(() => {
    const D = window.__dbg, v = D.rt().plan.vars[0], R = D.vR(v), e = D.eArr(R), mid = R.n >> 1;
    // même tracé sans altitude : référence à plat
    const plat = D.GD.prepare({ ...v.path, points: { coordinates: v.path.points.coordinates.map(([x, y]) => [x, y]) } }, []), f = D.eArr(plat);
    const t = D.unpackPath(D.packPath(v.path)).points.coordinates;
    return { climb: D.climb(R), montee: e[mid] - f[mid], descente: (e[R.n - 1] - e[mid]) - (f[R.n - 1] - f[mid]),
      ecartZ: Math.max(...t.map((q, i) => Math.abs(q[2] - v.path.points.coordinates[i][2]))), sansZ: D.climb(plat) };
  });
  expect(r.climb.up).toBeCloseTo(HAUT, 0);
  expect(r.climb.down).toBeCloseTo(HAUT, 0);
  expect(r.sansZ).toBeNull();
  // montée : m·g·Δh / 0,9 = 1900 × 9,81 × 600 / 3600 / 0,9 ≈ 3 453 Wh de plus qu'à plat (facteur de calibrage = 1)
  expect(r.montee).toBeGreaterThan(3453 * 0.98);
  expect(r.montee).toBeLessThan(3453 * 1.02);
  // descente douce (1 %) : l'énergie potentielle couvre une partie du tronçon, sans le rendre négatif
  expect(r.descente).toBeLessThan(-3000);
  expect(r.ecartZ).toBeLessThanOrEqual(0.05);
  expect(erreurs).toEqual([]);
});
