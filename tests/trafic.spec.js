// Info trafic et zones de vigilance : seulement le long du tracé calculé, icône ronde par cas, pilules à côté de la
// batterie en guidage, anneau orange du compteur. Itinéraire simulé (ligne droite Paris → Rouen), données simulées.
import { test, expect } from '@playwright/test';
import { barrieres, preparer } from './aide.js';

// la carte est dessinée sans carte graphique sur GitHub : 30 à 45 s par test, parfois plus
test.describe.configure({ timeout: 150_000 });

const N = 400, A = [2.3522, 48.8566], B = [1.0993, 49.4431], PEAGE = [100, 200];
const C = Array.from({ length: N + 1 }, (_, i) => [A[0] + (B[0] - A[0]) * i / N, A[1] + (B[1] - A[1]) * i / N]);
const km = (a, b) => Math.hypot((b[0] - a[0]) * 73, (b[1] - a[1]) * 111.2);
// itinéraire demandé par l'appli : lignes droites entre les points (A → B : le tracé ci-dessus) ; 75 km/h
function chemin(points) {
  const c = [points[0]], idx = [0];
  for (let k = 1; k < points.length; k++) {
    const a = points[k - 1], b = points[k], n = points.length === 2 && a[0] === A[0] && b[0] === B[0] ? N : Math.max(2, Math.ceil(km(a, b) / .3));
    for (let i = 1; i <= n; i++) c.push([a[0] + (b[0] - a[0]) * i / n, a[1] + (b[1] - a[1]) * i / n]);
    idx.push(c.length - 1);
  }
  const ins = idx.slice(1).map((z, k) => { const d = km(points[k], points[k + 1]) * 1000; return { sign: k ? 5 : 0, text: 'Continuez', street_name: 'A 13', interval: [idx[k], z], distance: d, time: d * 48 }; });
  const D = ins.reduce((t, x) => t + x.distance, 0), n = c.length - 1;
  return { distance: D, time: D * 48, points: { type: 'LineString', coordinates: c }, snapped_waypoints: { type: 'LineString', coordinates: points },
    instructions: [...ins, { sign: 4, text: 'Arrivée', street_name: '', interval: [n, n], distance: 0, time: 0 }],
    details: { toll: n === N ? [[0, PEAGE[0], 'no'], [...PEAGE, 'all'], [PEAGE[1], N, 'no']] : [[0, n, 'no']], street_ref: [[0, n, 'A 13']], road_class: [], max_speed: [] } };
}

async function ouvrirTrajet(page) {
  const erreurs = await preparer(page);
  await barrieres(page, [C[150], 7.3]);
  await donnees(page);
  await page.route('https://api.lawatture.fr/**', (r) => r.fulfill({ json: { paths: [chemin(JSON.parse(r.request().postData() || '{"points":[]}').points)] }, headers: { 'access-control-allow-origin': '*', 'access-control-allow-headers': '*' } }));
  await page.addInitScript((pts) => {
    localStorage.setItem('ve:mode', '"ev"');
    localStorage.setItem('ve:drv', JSON.stringify({ vigil: true }));
    if (!sessionStorage.getItem('test')) {
      sessionStorage.setItem('test', '1');
      sessionStorage.setItem('ve:reload', JSON.stringify({ pts, ch: [], planned: true, ok: true }));
    }
  }, [{ name: 'Paris', lon: A[0], lat: A[1] }, { name: 'Rouen', lon: B[0], lat: B[1] }]);
  await page.goto('index.html?sim=1');
  await page.locator('#btnVehOk').click({ timeout: 30_000 });      // fiche Véhicule, proposée au premier trajet
  await expect(page.locator('.rt-toll-tag')).toHaveCount(1, { timeout: 30_000 });
  return erreurs;
}
// point du tracé simulé à la fraction f
const P = (f) => [A[0] + (B[0] - A[0]) * f, A[1] + (B[1] - A[1]) * f];
const ev = (id, k, ty, geometry, extra = {}) => ({ type: 'Feature', geometry, properties: { id, k, ty, deb: new Date().toISOString(), src: 'Test', ...extra } });
async function donnees(page) {
  const trafic = { t: new Date().toISOString(), n: 4, f: { type: 'FeatureCollection', features: [
    ev('b1', 'bouchon', 'AbnormalTraffic/queuingTraffic', { type: 'LineString', coordinates: [P(.15), P(.16), P(.17), P(.18)] }, { q: 3000 }),
    ev('m1', 'meteo', 'PoorEnvironmentConditions/fog', { type: 'Point', coordinates: P(.22) }),
    ev('t1', 'travaux', 'ConstructionWorks/constructionWork', { type: 'Point', coordinates: P(.6) }),
    ev('a1', 'accident', 'Accident/accident', { type: 'Point', coordinates: [4.8357, 45.764] }),       // Lyon : hors trajet
  ] } };
  const vigil = { t: new Date().toISOString(), zones: [{ c: P(process.env.VG_DANS ? .006 : .02), r: 1500, v: 80 }] };
  const json = (r, j) => r.fulfill({ json: j, headers: { 'access-control-allow-origin': '*' } });
  await page.route(/\/data\/trafic\.json/, (r) => json(r, trafic));
  await page.route(/\/data\/vigilance\.json/, (r) => json(r, vigil));
}
const surCarte = (page) => page.evaluate(() => (window.__dbg.map().getSource('trafic')?.serialize().data?.features || []).map((f) => f.properties.img).sort());

test('info trafic : seulement le long du tracé, icônes rondes, pilules à côté de la batterie', async ({ page }) => {
  const erreurs = await ouvrirTrajet(page);
  // trajet planifié : les trois événements du tracé, pas l'accident de Lyon ; une icône par cas
  await expect.poll(() => surCarte(page), { timeout: 20_000 }).toEqual(['tri-bouchon', 'tri-brouillard', 'tri-travaux']);
  // bouton œil (tracé estompé) : icônes d'info trafic et de vigilance cachées aussi, pleines sinon
  const opac = () => page.evaluate(() => ['trafic-pt', 'vigil-pt'].map((id) => window.__dbg.map().getPaintProperty(id, 'icon-opacity') ?? 1));
  expect(await opac()).toEqual([1, 1]);
  await page.locator('#btnPeek').click();
  await expect.poll(opac).toEqual([0, 0]);
  await page.locator('#btnPeek').click();
  await expect.poll(opac).toEqual([1, 1]);
  await page.locator('#btnGo').click();
  await expect(page.locator('#nvBat')).toBeVisible({ timeout: 20_000 });
  // guidage : bouchon puis brouillard (à moins de 30 km), en pilules juste après la batterie
  await expect(page.locator('#nvTrafic img')).toHaveAttribute('src', /trafic\/bouchon\.png$/, { timeout: 20_000 });
  await expect(page.locator('#nvTrafic2 img')).toHaveAttribute('src', /trafic\/brouillard\.png$/);
  await expect(page.locator('#nvTrafic small')).toHaveText(/file 3/);
  const ordre = await page.evaluate(() => [...document.querySelectorAll('.nv-pills > :not([hidden])')].map((e) => e.id).filter((id) => id !== 'nvSimTag'));     // étiquette de la simulation
  expect(ordre.slice(0, 3)).toEqual(['nvBat', 'nvTrafic', 'nvTrafic2']);
  // zone de vigilance à moins de 3 km : anneau du compteur, icône et distance, sans vitesse, plus de pilule à part
  await expect(page.locator('#nvSpeed')).toHaveClass(/\bvg\b/);
  await expect(page.locator('#nvVigil')).toContainText(/vigilance dans|encore/);
  await expect(page.locator('#nvVigil img')).toBeVisible();
  await expect(page.locator('#nvVigil')).not.toContainText('80');
  await page.screenshot({ path: 'test-results/trafic-pilules.png' });
  // toucher une pilule : la bulle de l'événement, avec son icône
  await page.locator('#nvTrafic').click();
  await expect(page.locator('#nvTrPop')).toBeVisible();
  await expect(page.locator('#nvTrPop img')).toHaveAttribute('src', /bouchon/);
  await page.screenshot({ path: 'test-results/trafic-guidage.png' });
  expect(erreurs).toEqual([]);
});
