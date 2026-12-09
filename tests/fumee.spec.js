// Tests de fumée : l'appli démarre, la liste des bornes s'affiche avec ses adresses,
// et une source de données étrangère (?data=) est ignorée.
import { test, expect } from '@playwright/test';
import { preparer } from './aide.js';

test('démarre sans erreur JavaScript', async ({ page }) => {
  const erreurs = await preparer(page);
  await page.goto('index.html');
  await expect(page.locator('#btnMenu')).toBeVisible();
  await page.waitForTimeout(2000);
  expect(erreurs).toEqual([]);
});

test('raccourci « Bornes autour de moi » : cartes avec adresses', async ({ page }) => {
  const erreurs = await preparer(page);
  await page.goto('index.html?vue=bornes');
  const cartes = page.locator('#cards .ccard');
  await expect(cartes.first()).toBeVisible({ timeout: 20_000 });
  // régression : la liste ouverte avant la fin du chargement gardait « — » à la place des adresses
  await expect(cartes.first().locator('.addr')).not.toHaveText('—', { timeout: 20_000 });
  expect(erreurs).toEqual([]);
});

test('fiche d\'une borne depuis la liste', async ({ page }) => {
  await preparer(page);
  await page.goto('index.html?vue=bornes');
  await page.locator('#cards [data-go]').first().click({ timeout: 20_000 });
  await expect(page.locator('#stName')).not.toBeEmpty();
});

test('?data= vers un autre site est ignoré', async ({ page }) => {
  await preparer(page);
  const demandes = [];
  page.on('request', (r) => demandes.push(r.url()));
  await page.goto('index.html?vue=bornes&data=https://exemple.invalid/');
  await expect(page.locator('#cards .ccard').first()).toBeVisible({ timeout: 20_000 });
  expect(demandes.some((u) => new URL(u).hostname === 'exemple.invalid')).toBe(false);
  expect(demandes.some((u) => u.includes('raw.githubusercontent.com/alexkiddos/LaWatture/data/stations.json'))).toBe(true);
});
