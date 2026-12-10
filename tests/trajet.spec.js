// Trajet planifié et guidage : bulles de prix des péages et tiroir « Bornes à venir ».
// Le calcul d'itinéraire est simulé (ligne droite Paris → Rouen, payante du quart à la moitié du tracé).
import { test, expect } from '@playwright/test';
import { preparer } from './aide.js';

const N = 400, A = [2.3522, 48.8566], B = [1.0993, 49.4431], PEAGE = [100, 200];
const C = Array.from({ length: N + 1 }, (_, i) => [A[0] + (B[0] - A[0]) * i / N, A[1] + (B[1] - A[1]) * i / N]);
const CHEMIN = {
  distance: 112000, time: 5400000, points: { type: 'LineString', coordinates: C },
  snapped_waypoints: { type: 'LineString', coordinates: [C[0], C[N]] },
  instructions: [
    { sign: 0, text: 'Continuez', street_name: 'A 13', interval: [0, N], distance: 112000, time: 5400000 },
    { sign: 4, text: 'Arrivée', street_name: '', interval: [N, N], distance: 0, time: 0 },
  ],
  details: { toll: [[0, PEAGE[0], 'no'], [...PEAGE, 'all'], [PEAGE[1], N, 'no']], street_ref: [[0, N, 'A 13']], road_class: [], max_speed: [] },
};

async function ouvrirTrajet(page) {
  const erreurs = await preparer(page);
  await page.route('https://api.lawatture.fr/**', (r) => r.fulfill({ json: { paths: [CHEMIN] }, headers: { 'access-control-allow-origin': '*', 'access-control-allow-headers': '*' } }));
  await page.addInitScript((pts) => {
    localStorage.setItem('ve:mode', '"ev"');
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
const demarrer = async (page) => {
  await page.locator('#btnGo').click();
  await expect(page.locator('#nvBat')).toBeVisible({ timeout: 20_000 });
  await expect(page.locator('#sheetNav')).not.toHaveClass(/hidden/);
};
// position lue en une fois dans la page : la liste des bornes peut être redessinée entre deux appels de Playwright
const cadre = (page, cible) => page.evaluate((c) => { const r = document.querySelector(c).getBoundingClientRect(); return { x: r.x, y: r.y, width: r.width, height: r.height }; }, cible);
const glisser = async (page, cible, dy) => {
  const b = await cadre(page, cible), x = b.x + b.width / 2, y = b.y + b.height / 2;
  await page.mouse.move(x, y); await page.mouse.down();
  await page.mouse.move(x, y + dy / 2); await page.mouse.move(x, y + dy); await page.mouse.up();
};

test('prix des péages : au début de la portion payante, masquables dans les options', async ({ page }) => {
  const erreurs = await ouvrirTrajet(page);
  // la bulle est à un quart du trajet (début de la portion), entre le départ et l'arrivée sur la carte
  await page.waitForTimeout(1500);
  const pointe = async (s) => { const b = await page.locator(s).first().boundingBox(); return b.x + b.width / 2; };
  const [xa, xb] = [await pointe('.rt-stop >> nth=0'), await pointe('.rt-stop >> nth=1')], xp = await pointe('.rt-toll-tag');
  expect((xp - xa) / (xb - xa)).toBeGreaterThan(0.2);
  expect((xp - xa) / (xb - xa)).toBeLessThan(0.3);

  await demarrer(page);
  await expect(page.locator('.rt-toll-tag')).toHaveCount(1);
  await page.locator('#nvGrip').click();
  await page.locator('#nvOpts').click();
  const opt = page.locator('#drvOpts [data-d="tolls"]');
  await expect(opt).toHaveAttribute('aria-checked', 'true');
  await opt.click();
  await expect(opt).toHaveAttribute('aria-checked', 'false');
  await expect(page.locator('.rt-toll-tag')).toHaveCount(0);
  await opt.click();
  await expect(page.locator('.rt-toll-tag')).toHaveCount(1);
  expect(erreurs).toEqual([]);
});

test('tiroir batterie : niveau et prochaine borne, puis toute la fiche', async ({ page }) => {
  const erreurs = await ouvrirTrajet(page);
  await demarrer(page);
  const fiche = page.locator('#sheetNavBat'), lignes = page.locator('#nvUpList .nv-upr:visible'), reglage = fiche.locator('.nv-socrow'), titre = page.locator('#nvBatT');
  await page.locator('#nvBat').click();
  await expect(lignes).toHaveCount(1, { timeout: 20_000 });
  await expect(reglage).toBeVisible();
  await expect(titre).toBeHidden();
  await page.waitForTimeout(400);
  expect((await cadre(page, '#sheetNavBat .nv-socrow')).y).toBeLessThan((await cadre(page, '#nvUpList .nv-upr')).y);      // batterie au-dessus de la borne
  await reglage.locator('[data-soc="-5"]').click();
  await expect(reglage.locator('b')).toHaveText('95 %');
  await glisser(page, '#sheetNavBat .nv-soc', -120);         // la barre règle le niveau, elle ne déplace pas le tiroir
  await expect(lignes).toHaveCount(1);

  await glisser(page, '#nvUpList .nv-upr', -120);            // vers le haut, depuis la ligne : pas d'ouverture de la borne
  await expect(titre).toBeVisible();
  await expect(titre).toHaveText('Bornes à venir');
  expect(await lignes.count()).toBeGreaterThan(1);

  await page.waitForTimeout(400);
  await glisser(page, '#sheetNavBat .handle-zone', 120);     // vers le bas : position basse
  await expect(lignes).toHaveCount(1);
  await page.waitForTimeout(400);
  await page.locator('#sheetNavBat .handle-zone').click();   // toucher la poignée : bascule
  await expect(titre).toBeVisible();
  await page.locator('#sheetNavBat .handle-zone').click();
  await expect(titre).toBeHidden();
  await glisser(page, '#sheetNavBat .handle-zone', 90);      // encore vers le bas : fermée
  await expect(fiche).toHaveClass(/hidden/);

  await page.locator('#nvBat').click();                      // rouverte : toujours en position basse
  await expect(lignes).toHaveCount(1);
  await expect(page.locator('#btnNavBatX')).toBeHidden();    // croix : position haute seulement
  await page.waitForTimeout(400);
  await page.mouse.click(190, 250);                          // toucher au-dessus du tiroir : fermé
  await expect(fiche).toHaveClass(/hidden/);
  expect(erreurs).toEqual([]);
});
