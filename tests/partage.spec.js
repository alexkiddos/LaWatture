// Partage d'un trajet : lien « #trajet=… » et fichier GPX (js/partage.js). Le calcul d'itinéraire est simulé.
import fs from 'node:fs';
import { test, expect } from '@playwright/test';
import { barrieres, preparer } from './aide.js';

test.describe.configure({ timeout: 120_000 });
const A = [2.3522, 48.8566], B = [1.0993, 49.4431], N = 300;
// ligne entre les points, avec un léger virage ; « decale » : autre route (carte du serveur changée)
function chemin(points, decale = 0) {
  const c = [], idx = [0];
  points.slice(1).forEach((b, k) => { const a = points[k]; for (let i = k ? 1 : 0; i <= N; i++) c.push([a[0] + (b[0] - a[0]) * i / N, a[1] + (b[1] - a[1]) * i / N + Math.sin(i / N * Math.PI) * (.02 + decale), 50 + i % 7]); idx.push(c.length - 1); });
  const n = c.length - 1;
  return { distance: 120000, time: 5400000, points: { type: 'LineString', coordinates: c }, snapped_waypoints: { type: 'LineString', coordinates: points },
    instructions: [...idx.slice(1).map((z, k) => ({ sign: k ? 5 : 0, text: "Continuez sur l'A 13", street_name: 'A 13', interval: [idx[k], z], distance: 60000, time: 2700000 })), { sign: 4, text: 'Arrivée', interval: [n, n], distance: 0, time: 0 }],
    details: { toll: [[0, 100, 'no'], [100, 200, 'all'], [200, n, 'no']], street_ref: [[0, n, 'A 13']], max_speed: [], roundabout: [] } };
}
async function appli(page, { trajet, decale = () => 0, partage = 'copie', interrompu = false } = {}) {
  const erreurs = await preparer(page), demandes = [];
  await barrieres(page);
  await page.route('https://api.lawatture.fr/**', (r) => { const q = JSON.parse(r.request().postData() || '{"points":[]}'); demandes.push(q); return r.fulfill({ json: { paths: [chemin(q.points, decale())] }, headers: { 'access-control-allow-origin': '*', 'access-control-allow-headers': '*' } }); });
  await page.addInitScript(([pts, mode, interrompu]) => {
    if (interrompu) localStorage.setItem('ve:navSave', JSON.stringify({ t: Date.now(), ch: [], pts: [{ name: 'Lyon', lon: 4.83, lat: 45.76 }], start: { name: 'x', lon: 2, lat: 48 } }));
    localStorage.setItem('ve:mode', '"nav"');
    window.envois = [];
    if (mode === 'android') window.LWPartage = { texte: (t, x) => window.envois.push(x), fichier: (n, x) => window.envois.push([n, x]) };
    else { Object.defineProperty(navigator, 'share', { value: undefined, configurable: true }); navigator.clipboard.writeText = async (t) => { window.envois.push(t); }; }
    if (pts && !sessionStorage.getItem('test')) { sessionStorage.setItem('test', '1'); sessionStorage.setItem('ve:reload', JSON.stringify({ pts, ch: [], planned: true, ok: true })); }
  }, [trajet, partage, interrompu]);
  return { erreurs, demandes };
}
const TRAJET = [{ name: 'Ma position', icon: 'locate', lon: A[0], lat: A[1] }, { name: "L'étape <b>x</b>", label: 'Vernon, Eure', lon: 1.48, lat: 49.09 }, { name: 'Rouen', lon: B[0], lat: B[1] }];
const pret = async (page) => {
  await expect.poll(() => coords(page), { timeout: 40_000 }).not.toBeNull();
  await page.locator('#rtGrip').click();                          // panneau déplié : le bouton Partager apparaît
  await expect(page.locator('#btnPlShare')).toBeVisible();
};
const lienDe = async (page) => {
  await page.locator('#btnPlShare').click(); await page.locator('#btnPtLien').click();
  await expect.poll(() => page.evaluate(() => window.envois.length)).toBe(1);
  return page.evaluate(() => window.envois.pop());
};
const coords = (page) => page.evaluate(() => { const r = window.__dbg.rt(); return r?.plan?.vars.length && !r.plan.busy ? r.plan.vars[r.plan.sel].path.points.coordinates.map(c => [c[0], c[1]]) : null; });
async function autreAppareil(browser, lien, opts) {
  const ctx = await browser.newContext({ viewport: { width: 390, height: 844 }, serviceWorkers: 'block' }), p = await ctx.newPage(), r = await appli(p, opts);
  await p.goto(lien.replace(/^https?:\/\/[^/]+\//, '/').replace('#', '?sim=1#'));
  return { p, ctx, ...r };
}

test('lien court : la même route s\'ouvre sur un autre appareil, sans prendre sa position', async ({ page, browser }) => {
  const un = await appli(page, { trajet: TRAJET }); await page.goto('index.html?sim=1'); await pret(page);
  const envoi = await lienDe(page), url = envoi.split('\n').pop(), avant = await coords(page);
  expect(url).toContain('#trajet=LT1.'); expect(url.length).toBeLessThan(2000);
  const deux = await autreAppareil(browser, url, { trajet: null, interrompu: true });
  await pret(deux.p);
  await expect.poll(async () => (await coords(deux.p))?.length).toBe(avant.length);
  expect(await coords(deux.p)).toEqual(avant.map(c => [Math.round(c[0] * 1e5) / 1e5, Math.round(c[1] * 1e5) / 1e5]));
  expect(deux.p.url()).not.toContain('#trajet');
  await expect(deux.p.locator('#sheetResume')).toHaveClass(/hidden/);      // le trajet reçu passe avant un guidage interrompu
  const pts = await deux.p.evaluate(() => window.__dbg.rt().pts);
  expect(pts.map(p => p.name)).toEqual(['Point de départ', 'L’étape bx/b', 'Rouen']); expect(pts[0].icon).toBeUndefined();
  expect(await deux.p.evaluate(() => localStorage.getItem('ve:plans'))).toBeNull();      // rien n'est enregistré sans le demander
  const propres = (e) => e.filter(x => !/Failed to fetch/.test(x));
  expect(propres(un.erreurs)).toEqual([]); expect(propres(deux.erreurs)).toEqual([]);
  await deux.ctx.close();
});

test('le serveur ne redonne plus la même route : le lien contient le tracé, rouvert sans calcul', async ({ page, browser }) => {
  let d = 0;
  await appli(page, { trajet: TRAJET, decale: () => d }); await page.goto('index.html?sim=1'); await pret(page);
  const avant = await coords(page); d = .05;
  const url = (await lienDe(page)).split('\n').pop();
  const deux = await autreAppareil(browser, url, { decale: () => .05 });
  await pret(deux.p);
  await expect.poll(() => coords(deux.p)).not.toBeNull();
  expect(deux.demandes).toEqual([]);
  const m = await deux.p.evaluate(([a, b]) => window.LWPartageTrajet.meme(a, b, 3), [avant, await coords(deux.p)]);
  expect(m).toBe(true);
  await deux.ctx.close();
});

test('lien court ouvert après un changement de carte : l\'utilisateur est prévenu', async ({ page, browser }) => {
  await appli(page, { trajet: TRAJET }); await page.goto('index.html?sim=1'); await pret(page);
  const deux = await autreAppareil(browser, (await lienDe(page)).split('\n').pop(), { decale: () => .05 });
  await expect(deux.p.locator('#toast')).toContainText('La carte a changé', { timeout: 40_000 });
  await deux.ctx.close();
});

test('GPX : étapes et tracé complet, avec altitudes ; appli Android par son pont', async ({ page }) => {
  await appli(page, { trajet: TRAJET }); await page.goto('index.html?sim=1'); await pret(page);
  await page.locator('#btnPlShare').click();
  const [f] = await Promise.all([page.waitForEvent('download'), page.locator('#btnPtGpx').click()]);
  expect(f.suggestedFilename()).toMatch(/^[a-z0-9-]+\.gpx$/);
  const lire = (x) => page.evaluate((t) => { const d = new DOMParser().parseFromString(t, 'application/xml'); return { err: d.querySelectorAll('parsererror').length, wpt: [...d.querySelectorAll('wpt > name')].map(e => e.textContent), pts: d.querySelectorAll('trkpt').length, ele: d.querySelectorAll('trkpt > ele').length }; }, x);
  const n = (await coords(page)).length, attendu = { err: 0, wpt: ['Point de départ', "L'étape <b>x</b>", 'Rouen'], pts: n, ele: n };
  expect(await lire(fs.readFileSync(await f.path(), 'utf8'))).toEqual(attendu);
  await page.evaluate(() => { window.LWPartage = { fichier: (a, b) => window.envois.push([a, b]) }; });
  await page.locator('#btnPlShare').click(); await page.locator('#btnPtGpx').click();
  const [nom, x] = await page.evaluate(() => window.envois.pop());
  expect(nom).toBe(f.suggestedFilename()); expect(await lire(x)).toEqual(attendu);
});

test('lien abîmé refusé ; lien collé dans le menu ou reçu appli ouverte', async ({ page }) => {
  await appli(page, { partage: 'android' }); await page.goto('index.html?sim=1');
  await page.evaluate(() => { location.hash = '#trajet=LT1.zabc'; });
  await expect(page.locator('#toast')).toContainText('illisible');
  const url = await page.evaluate(([a, b]) => window.LWPartageTrajet.lien({ v: 1, titre: 'x', profil: 'pirate', pts: [{ name: 'A"<img src=x>', lon: a[0], lat: a[1], icon: '"><b>' }, { name: 'B', lon: b[0], lat: b[1] }] }), [A, B]);
  const o = await page.evaluate((u) => window.LWPartageTrajet.lire(u), url);
  expect(o.profil).toBe('car'); expect(JSON.stringify(o.pts)).not.toMatch(/[<>]|icon/);
  await page.locator('#btnMenu').click(); await page.locator('#btnTrImporter').click(); await page.locator('#trCode').fill(url);
  await expect(page.locator('#sheetTransfert')).toHaveClass(/hidden/); await pret(page);
});
