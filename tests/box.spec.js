// Boîtier de voiture (AI Box) : boutons de zoom en plein écran, guidage compact en écran partagé ; carte allégée, numéro de
// route après un rond-point et annonces confiées à l'appli Android (LWVoix).
import { test, expect } from '@playwright/test';
import { preparer } from './aide.js';

// tracé droit vers l'est, rond-point au milieu (anneau sans numéro, comme dans les réponses de GraphHopper)
const N = 200, C = Array.from({ length: N + 1 }, (_, i) => [2 + i * .001, 48.8]);
const TRAJET = { distance: 14650, time: 900000, points: { type: 'LineString', coordinates: C }, snapped_waypoints: { type: 'LineString', coordinates: [C[0], C[N]] },
  instructions: [{ sign: 0, text: 'Continuez', street_name: '', interval: [0, 100], distance: 7325, time: 450000 },
    { sign: 6, exit_number: 2, text: 'Au rond-point', street_name: 'Route de Saverne', interval: [100, N], distance: 7325, time: 450000 },
    { sign: 4, text: 'Arrivée', street_name: '', interval: [N, N], distance: 0, time: 0 }],
  details: { toll: [], street_ref: [[0, 100, 'D 12'], [101, N, 'D 604']], roundabout: [[0, 100, false], [100, 101, true], [101, N, false]], max_speed: [] } };

async function guider(page, taille) {
  await page.setViewportSize(taille);
  const erreurs = await preparer(page);
  await page.route('https://api.lawatture.fr/**', (r) => r.fulfill({ json: { paths: [TRAJET] }, headers: { 'access-control-allow-origin': '*', 'access-control-allow-headers': '*' } }));
  await page.addInitScript((pts) => {
    window.__dit = []; window.LWVoix = { dire: (t) => window.__dit.push(t), taire() {}, parle: () => false, souci: () => '' };
    localStorage.setItem('ve:mode', '"car"');
    sessionStorage.setItem('ve:reload', JSON.stringify({ pts, ch: [], planned: true, ok: true }));
  }, [{ name: 'A', lon: C[0][0], lat: C[0][1] }, { name: 'B', lon: C[N][0], lat: C[N][1] }]);
  await page.goto('index.html?sim=1');
  await expect(page.locator('#btnGo')).toBeEnabled({ timeout: 30_000 });
  if (await page.locator('#btnVehOk').isVisible()) await page.locator('#btnVehOk').click();
  await expect(page.locator('#splash')).toBeHidden({ timeout: 15_000 });
  await page.locator('#btnGo').click();
  await expect(page.locator('#sheetNav')).not.toHaveClass(/hidden/);
  await page.evaluate(() => { const m = window.__nav.S.sim; m.s = 6900; });
  await expect(page.locator('#nvIn')).toContainText('Route de Saverne', { timeout: 15_000 });
  return erreurs;
}
/** Deux éléments visibles ne se chevauchent pas. */
const separes = async (page, ids) => {
  const b = await Promise.all(ids.map(async (id) => [id, await page.locator(id).boundingBox()]));
  for (let i = 0; i < b.length; i++) for (let j = i + 1; j < b.length; j++) {
    const [p, q] = [b[i][1], b[j][1]];
    expect(p.x + p.width <= q.x || q.x + q.width <= p.x || p.y + p.height <= q.y || q.y + q.height <= p.y, `${b[i][0]} / ${b[j][0]}`).toBe(true);
  }
};

test('plein écran : boutons de zoom, numéro de route au rond-point, annonces par l\'appli', async ({ page }) => {
  const erreurs = await guider(page, { width: 780, height: 465 });
  await expect(page.locator('#nvIn .nv-ref')).toHaveText('D 604');
  await expect(page.locator('#btnZoomIn')).toBeVisible();
  await separes(page, ['#nvBan', '#nvLayers', '#nvCompass', '#btnZoomIn', '#btnZoomOut', '#nvVoice', '#nvView', '#sheetNav']);
  await expect.poll(() => page.evaluate(() => window.__dit.join(' | ')), { timeout: 20_000 }).toContain('deuxième sortie vers la D 604');
  await page.screenshot({ path: 'test-results/box-plein.png' });
  await page.setViewportSize({ width: 780, height: 405 });                                     // barres d'Android affichées
  await separes(page, ['#nvLayers', '#nvCompass', '#btnZoomIn', '#btnZoomOut', '#nvVoice', '#nvView']);
  expect(erreurs).toEqual([]);
});

for (const taille of [{ width: 557, height: 460 }, { width: 500, height: 360 }]) test(`écran partagé ${taille.width} × ${taille.height} : guidage compact, rien ne se chevauche`, async ({ page }) => {
  const erreurs = await guider(page, taille);
  await expect(page.locator('body')).toHaveClass(/court/);
  await expect(page.locator('#nvLayers')).toBeHidden();
  await separes(page, ['#nvBan', '#nvCompass', '#btnZoomIn', '#btnZoomOut', '#nvVoice', '#nvView', '#nvSpeed', '#sheetNav']);
  expect((await page.locator('#sheetNav').boundingBox()).height).toBeLessThan(75);
  await page.screenshot({ path: `test-results/box-partage-${taille.width}.png` });
  await page.locator('#nvBig').click(); await expect(page.locator('#nvEnd')).toBeVisible();     // panneau déplié : « Fin » accessible
  await expect.poll(async () => { const b = await page.locator('#nvEnd').boundingBox(); return b.y + b.height <= taille.height; }).toBe(true);
  expect(erreurs).toEqual([]);
});

test('carte native : un appui long en 2D ou en aperçu pose le point vu à l\'écran (rien en 3D)', async ({ page }) => {
  await page.addInitScript(() => {
    window.__pose = [];
    const f = { dispo: () => true, lieu: (x, y, n) => setTimeout(() => window.lwLieu(n, 7.5, 48.7), 30), point: (j) => window.__pose.push(j) };
    window.LWNatif = new Proxy(f, { get: (o, k) => o[k] || (() => {}) });
  });
  const erreurs = await guider(page, { width: 780, height: 465 });
  const appui = () => page.locator('#map canvas').first().click({ button: 'right', position: { x: 560, y: 200 }, force: true });
  await appui(); await page.waitForTimeout(400);                                                      // suivi 3D : rien
  await expect(page.locator('#sheetPin')).toHaveClass(/hidden/); expect(await page.evaluate(() => window.__pose.filter((j) => j !== '[]').length)).toBe(0);
  await page.locator('#nvCompass').click(); await expect(page.locator('#nvCompass')).toContainText('2D');
  await appui();
  await expect(page.locator('#pinCoords')).toHaveText('48.70000, 7.50000');
  expect(await page.evaluate(() => window.__pose.at(-1))).toBe('[7.5,48.7]');
  await page.locator('#sheetPin [aria-label="Fermer"]').first().click();
  await expect.poll(() => page.evaluate(() => window.__pose.at(-1))).toBe('[]');
  await page.locator('#nvCompass').click(); await expect(page.locator('#nvCompass')).toContainText('3D');
  await page.locator('#nvView').click(); await page.waitForTimeout(800); await appui();                // aperçu, même si le suivi est en 3D
  await expect(page.locator('#sheetPin')).not.toHaveClass(/hidden/);
  expect(erreurs).toEqual([]);
});
