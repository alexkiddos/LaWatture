// Position : préparation (positions espacées), conduite sans trajet dès qu'on roule, guidage, sortie du tracé.
// Le GPS est simulé dans la page (window.__gps), la carte est lue par window.__carte.
import { test, expect } from '@playwright/test';
import { preparer } from './aide.js';

test.describe.configure({ timeout: 180_000 });
const A = [2.3522, 48.8566], N = 400;

// ligne droite entre deux points, 50 km/h limité à 70
function chemin(points) {
  const [a, b] = [points[0], points.at(-1)], c = Array.from({ length: N + 1 }, (_, i) => [a[0] + (b[0] - a[0]) * i / N, a[1] + (b[1] - a[1]) * i / N]);
  const d = Math.hypot((b[0] - a[0]) * 73300, (b[1] - a[1]) * 111200);
  return { distance: d, time: d * 72, points: { type: 'LineString', coordinates: c }, snapped_waypoints: { type: 'LineString', coordinates: points },
    instructions: [{ sign: 0, text: 'Continuez', street_name: 'Rue du Test', interval: [0, N], distance: d, time: d * 72 }, { sign: 4, text: 'Arrivée', street_name: '', interval: [N, N], distance: 0, time: 0 }],
    details: { toll: [[0, N, 'no']], street_ref: [[0, N, 'D 7']], road_class: [], max_speed: [[0, N, 70]] } };
}
async function ouvrir(page, { trajet = null, orient = '3d', theme = null } = {}) {
  const erreurs = await preparer(page);
  await page.route('https://api.lawatture.fr/**', (r) => r.fulfill({ json: { paths: [chemin(JSON.parse(r.request().postData() || '{"points":[[0,0],[1,1]]}').points)] }, headers: { 'access-control-allow-origin': '*', 'access-control-allow-headers': '*' } }));
  await page.addInitScript(({ A, trajet, orient, theme }) => {
    localStorage.setItem('ve:mode', '"nav"'); localStorage.setItem('ve:navOrient', JSON.stringify(orient)); if (theme) localStorage.setItem('ve:theme', JSON.stringify(theme));
    if (trajet) sessionStorage.setItem('ve:reload', JSON.stringify({ pts: trajet, ch: [], planned: true, ok: true }));
    let M; Object.defineProperty(window, 'maplibregl', { configurable: true, get: () => M, set: (v) => { const O = v.Map; M = { ...v, Map: class extends O { constructor(o) { super(o); window.__carte = this; } } }; } });
    const G = window.__gps = { p: A.slice(), v: 0, cap: 0, lues: 0, suivi: null };
    const pos = () => ({ coords: { longitude: G.p[0], latitude: G.p[1], accuracy: 6, speed: G.v, heading: G.v > 1 ? G.cap : null }, timestamp: Date.now() });
    const geo = { getCurrentPosition: (ok) => { G.lues++; setTimeout(() => ok(pos()), 20); }, watchPosition: (ok) => { G.suivi = ok; setTimeout(() => ok(pos()), 20); return 1; }, clearWatch: () => { G.suivi = null; } };
    Object.defineProperty(navigator, 'geolocation', { configurable: true, value: geo });
    setInterval(() => {
      const k = G.cap * Math.PI / 180; G.p = [G.p[0] + G.v * Math.sin(k) / (111320 * Math.cos(G.p[1] * Math.PI / 180)), G.p[1] + G.v * Math.cos(k) / 110540];
      G.suivi?.(pos());
    }, 1000);
  }, { A, trajet, orient, theme });
  await page.goto('index.html');
  await expect(page.locator('#splash')).toHaveCount(0, { timeout: 30_000 });
  return erreurs;
}
const gps = (page, o) => page.evaluate((o) => Object.assign(window.__gps, o), o);
const lire = (page) => page.evaluate(() => { const m = window.__carte, c = m.getCenter(), g = window.__gps;
  return { cap: m.getBearing(), incl: m.getPitch(), zoom: m.getZoom(), ecart: Math.hypot((c.lng - g.p[0]) * 73300, (c.lat - g.p[1]) * 111200), lues: g.lues, suivi: !!g.suivi }; });
const ecartCap = (a, b) => Math.abs(((a - b) % 360 + 540) % 360 - 180);
const libre = (page) => expect(page.locator('body')).toHaveClass(/\blibre\b/, { timeout: 30_000 });

test('à l\'arrêt : positions espacées, GPS au repos ; en roulant : conduite, puis carte libre à la demande', async ({ page }) => {
  const erreurs = await ouvrir(page);
  const a = await lire(page); await page.waitForTimeout(12_000); const b = await lire(page);
  expect(b.suivi).toBe(false); expect(b.lues - a.lues).toBeLessThanOrEqual(2);
  await gps(page, { v: 14, cap: 90 });
  await libre(page); await page.waitForTimeout(3000);
  let e = await lire(page);
  expect(e.suivi).toBe(true); expect(ecartCap(e.cap, 90)).toBeLessThan(3); expect(e.incl).toBeCloseTo(52, 0); expect(e.ecart).toBeLessThan(40);
  await expect(page.locator('#nvLim')).toHaveText('70'); await expect(page.locator('#lbRue')).toContainText('D 7');
  // 3D : carte verrouillée ; 2D : geste, puis retour au suivi
  const g = async () => { await page.mouse.move(200, 300); await page.mouse.down(); await page.mouse.move(120, 220, { steps: 6 }); await page.mouse.up(); };
  await g(); await page.waitForTimeout(500); expect((await lire(page)).ecart).toBeLessThan(40);
  await page.locator('#lbCompass').click(); await page.waitForTimeout(1200);
  e = await lire(page); expect(ecartCap(e.cap, 0)).toBeLessThan(1); expect(e.incl).toBe(0);
  // (doigt posé puis contrôle : en rendu logiciel, le glissé entier peut durer plus que les 10 s du retour au suivi)
  await page.mouse.move(200, 300); await page.mouse.down(); await expect(page.locator('#nvRecenter')).not.toHaveClass(/hidden/);
  await page.mouse.move(120, 220, { steps: 2 }); await page.mouse.up();
  await page.evaluate(() => document.querySelector('#nvRecenter').click()); await page.waitForTimeout(800); expect((await lire(page)).ecart).toBeLessThan(40);
  // « Ma position » en conduite : carte libre, la vue ne revient pas seule ; nouvel appui : elle revient
  await page.locator('#btnLocate').click(); await expect(page.locator('body')).not.toHaveClass(/\blibre\b/);
  await page.waitForTimeout(4000); await expect(page.locator('body')).not.toHaveClass(/\blibre\b/);
  await page.locator('#btnLocate').click(); await libre(page);
  expect(erreurs).toEqual([]);
});

test('guidage : hors du tracé, la carte suit la position et le cap du GPS ; « Fin » en roulant passe à la conduite', async ({ page }) => {
  const erreurs = await ouvrir(page, { trajet: [{ name: 'Départ', lon: A[0], lat: A[1] }, { name: 'Arrivée', lon: A[0], lat: A[1] + .3 }] });
  await expect(page.locator('#btnGo')).toBeVisible({ timeout: 30_000 }); await page.waitForTimeout(1500);
  await page.locator('#btnGo').click(); await expect(page.locator('#sheetNav')).not.toHaveClass(/hidden/);
  await gps(page, { v: 14, cap: 0 }); await page.waitForTimeout(8000);
  let e = await lire(page); expect(ecartCap(e.cap, 0)).toBeLessThan(2); expect(e.ecart).toBeLessThan(40);
  // on tourne à droite : le tracé continue tout droit
  await gps(page, { cap: 90 }); await page.waitForTimeout(9000);
  await expect(page.locator('#nvIn')).toContainText('Hors du tracé');
  e = await lire(page); expect(ecartCap(e.cap, 90)).toBeLessThan(3); expect(e.ecart).toBeLessThan(40);
  await gps(page, { cap: 180 }); await page.waitForTimeout(4000);
  e = await lire(page); expect(ecartCap(e.cap, 180)).toBeLessThan(4); expect(e.ecart).toBeLessThan(40);
  await expect(page.locator('#lbRue')).toContainText('D 7', { timeout: 12_000 });
  // demi-tour sur le tracé lui-même : la voiture est montrée dans son sens
  await page.evaluate((a) => { window.__gps.p = [a[0], a[1] + .002]; window.__gps.cap = 0; }, A); await page.waitForTimeout(9000);
  e = await lire(page); expect(ecartCap(e.cap, 0)).toBeLessThan(3); expect(e.ecart).toBeLessThan(40); await expect(page.locator('#nvIn')).not.toContainText('Hors du tracé');
  await gps(page, { cap: 180 }); await page.waitForTimeout(6000);
  e = await lire(page); expect(ecartCap(e.cap, 180)).toBeLessThan(4); expect(e.ecart).toBeLessThan(40);
  await page.locator('#nvGrip').click(); await page.waitForTimeout(600); await page.locator('#nvEnd').click();
  await libre(page); await page.waitForTimeout(1500);
  e = await lire(page); expect(ecartCap(e.cap, 180)).toBeLessThan(4); expect(e.incl).toBeCloseTo(52, 0); expect(e.ecart).toBeLessThan(40);
  expect(erreurs).toEqual([]);
});

test('boutons + et − : tablette en paysage seulement, sans perdre le suivi', async ({ page }) => {
  await page.setViewportSize({ width: 1280, height: 800 });
  const erreurs = await ouvrir(page);
  await expect(page.locator('#btnZoomIn')).toBeVisible();
  const z = (await lire(page)).zoom; await page.locator('#btnZoomOut').click(); await page.waitForTimeout(600);
  expect((await lire(page)).zoom).toBeCloseTo(z - 1, 1);
  await gps(page, { v: 14, cap: 45 }); await libre(page); await page.waitForTimeout(4000);
  const z1 = (await lire(page)).zoom; await page.locator('#btnZoomIn').click(); await page.waitForTimeout(800);
  const e = await lire(page); expect(e.zoom).toBeGreaterThan(z1 + .7); expect(e.ecart).toBeLessThan(40); expect(ecartCap(e.cap, 45)).toBeLessThan(3);
  for (const s of [{ width: 390, height: 844 }, { width: 844, height: 390 }]) { await page.setViewportSize(s); await expect(page.locator('#btnZoomIn')).toBeHidden(); }
  expect(erreurs).toEqual([]);
});

test('zoom : continu avec la vitesse, approche selon le temps ; voiture claire sur carte sombre', async ({ page }) => {
  await ouvrir(page, { theme: 'night' });
  const r = await page.evaluate(() => { const G = window.LW2.guidage, x = { kind: 'right', sign: 2 }, l = []; for (let v = 0; v <= 40; v += .1) l.push(G.zoomVitesse(v));
    return { saut: Math.max(...l.slice(1).map((z, i) => Math.abs(z - l[i]))), monte: l.some((z, i) => i && z > l[i - 1] + 1e-9), bouts: [l[0], l.at(-1)],
      ap: [[340, 28], [330, 28], [200, 8], [140, 8], [300, 8, true], [500, 8, true]].map(a => G.zoomOf(x, ...a) > 0) }; });
  expect(r.saut).toBeLessThan(.02); expect(r.monte).toBe(false); expect(r.bouts).toEqual([16.8, 15.2]);
  expect(r.ap).toEqual([false, true, false, true, true, false]);
  await gps(page, { v: 14, cap: 90 }); await libre(page);
  expect(await page.locator('.nv-car .f').evaluate(e => getComputedStyle(e).fill)).toBe('rgb(255, 255, 255)');
});

test('« Guidage interrompu » sans réponse : la fiche se replie en roulant et laisse la vue de conduite', async ({ page }) => {
  await page.addInitScript(() => localStorage.setItem('ve:navSave', JSON.stringify({ t: Date.now(), soc: 80, ok: true, mode: 'nav', start: { name: 'A', lon: 2.35, lat: 48.85 }, pts: [{ name: 'Rouen', lon: 1.09, lat: 49.44 }], ch: [], at: null })));
  const erreurs = await ouvrir(page);
  await expect(page.locator('#sheetResume')).not.toHaveClass(/hidden/, { timeout: 15_000 });
  await gps(page, { v: 14, cap: 90 }); await libre(page);
  await expect(page.locator('#sheetResume')).toHaveClass(/hidden/);
  expect(await page.evaluate(() => !!localStorage.getItem('ve:navSave'))).toBe(true);
  // à l'arrêt depuis 90 s : la reprise est de nouveau proposée
  await gps(page, { v: 0 }); await expect(page.locator('#sheetResume')).not.toHaveClass(/hidden/, { timeout: 110_000 });
  expect(erreurs).toEqual([]);
});
