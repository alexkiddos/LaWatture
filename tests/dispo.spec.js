// Disponibilité par puissance : seuls comptent les points de la puissance demandée (les rapides d'une station
// rapide, sauf filtre de puissance). Données factices : une station de 120 kW dont les deux points rapides sont
// occupés et les deux points de 22 kW libres, et une station de 22 kW.
import { test, expect } from '@playwright/test';
import { preparer } from './aide.js';

const V = 'essai-dispo';
const stations = {
  v: V, t: '2026-12-21T10:00:00+00:00', f: 2, nets: ['Lidl', 'Ville'],
  cols: ['lon', 'lat', 'kw', 'n', 'nets', 'pc'],
  rows: [[2.3530, 48.8570, 120, 4, [0], [0, 2, 2, 0]], [2.3560, 48.8580, 22, 2, [1], [0, 2, 0, 0]]],
};
const details = { v: V, cols: ['site', 'addr', 'plugs', 'h24', 'cb'],
  rows: [['Lessay', 'Rue du Ferrage 15, Lessay', [['ccs', 2, 120], ['t2', 2, 22]], 1, 1], ['', 'Place de la Mairie, Paris', [['t2', 2, 22]], 0, 0]] };

async function donnees(page) {
  const now = new Date().toISOString();
  const status = { v: V, t: now, f: 2, s: [[0, 2, 4, 3, [[2, 2, 2], [3, 0, 2]]], [1, 1, 2, 5, [[2, 1, 2]]]] };
  const json = (b) => ({ status: 200, contentType: 'application/json', headers: { 'access-control-allow-origin': '*' }, body: JSON.stringify(b) });
  await page.route(/\/data\/stations\.json/, (r) => r.fulfill(json(stations)));
  await page.route(/\/data\/status\.json/, (r) => r.fulfill(json(status)));
  await page.route(/\/data\/meta\.json/, (r) => r.fulfill(json({ dyn_at: now, version: V })));
  await page.route(/\/data\/details\.json/, (r) => r.fulfill(json(details)));
  await page.route(/\/data\/details\/-?\d+_-?\d+\.json/, (r) => r.fulfill({ status: 404, body: '404: Not Found' }));
}

test('station rapide : rapides occupés, en rouge, même si les 22 kW sont libres', async ({ page }) => {
  const erreurs = await preparer(page);
  await donnees(page);
  await page.goto('index.html?vue=bornes');
  const carte = page.locator('#cards .ccard').filter({ hasText: 'Lidl' });
  await expect(carte).toBeVisible({ timeout: 20_000 });
  await expect(carte.locator('.avx')).toHaveClass(/busy/);
  await expect(carte.locator('.avx')).toHaveText('0/2');
  // fiche : prises avec la dispo de leur puissance, celle des 22 kW atténuée, un point par point de charge
  await carte.locator('[data-go]').first().click();
  const lignes = page.locator('#stMore .st-av > div');
  await expect(lignes).toHaveCount(2);
  await expect(lignes.nth(0)).toContainText('CCS · 120 kW');
  await expect(lignes.nth(0).locator('.avd i.b')).toHaveCount(2);
  await expect(lignes.nth(1)).toHaveClass(/dim/);
  await expect(lignes.nth(1).locator('.avd i.f')).toHaveCount(2);
  expect(erreurs).toEqual([]);
});

test('filtre « 22 kW et plus » : les 22 kW comptent, la station passe en libre', async ({ page }) => {
  await preparer(page);
  await donnees(page);
  await page.addInitScript(() => localStorage.setItem('ve:filters', JSON.stringify({ speed: 2 })));
  await page.goto('index.html?vue=bornes');
  const carte = page.locator('#cards .ccard').filter({ hasText: 'Lidl' });
  await expect(carte.locator('.avx')).toHaveClass(/free/, { timeout: 20_000 });
  await expect(carte.locator('.avx')).toHaveText('2/4');
});
