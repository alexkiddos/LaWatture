// Calcul des péages par gares (js/peages.js) avec la vraie grille peages.json, sans réseau.
import { test, expect } from '@playwright/test';
import fs from 'fs';
import '../js/peages.js';

const T = JSON.parse(fs.readFileSync(new URL('../peages.json', import.meta.url))), calcul = globalThis.LW2.peages.creer(T);
const point = (nom) => T.points.find((p) => p[3] === nom);
const prix = (a, b) => T.prix[`${a}|${b}`] ?? T.prix[`${b}|${a}`];
const MARDI = new Date(2026, 11, 29, 11);
// tracé payant qui franchit les points donnés (sommets 100 m avant et après), avec un écart entre deux pour ne croiser aucune autre gare
const trace = (pts, toll = 'all') => {
  const c = pts.flatMap(([x, y], i) => [...(i && Math.abs(y - pts[i - 1][1]) > 0.1 ? [[x + 0.3, y]] : []), [x - 0.001, y], [x + 0.001, y]]);
  return { points: { coordinates: c }, details: { toll: [[0, c.length - 1, toll]], street_ref: [[0, c.length - 1, 'A 1']] } };
};

test('toutes les gares citées ont un prix, tous les prix sont plausibles', () => {
  const connues = new Set(Object.keys(T.prix).flatMap((k) => k.split('|')));
  expect(T.points.length).toBeGreaterThan(1500);
  expect(T.points.filter((p) => p[2].length && p[5] == null && !p[2].some((n) => connues.has(n)))).toEqual([]);
  expect(Object.entries(T.prix).filter(([, v]) => !(v >= 0 && v < 150))).toEqual([]);
});

test('réseau à ticket : prix entrée → sortie, identique dans les deux sens', () => {
  const a = point('Mâcon Sud'), b = point('Beaune Sud'), p = prix('aprr:MACON SUD', 'aprr:BEAUNE SUD');
  expect(p).toBeGreaterThan(0);
  for (const t of [[a, b], [b, a]]) expect(calcul(trace(t), MARDI)).toMatchObject({ sur: p, eurKm: 0 });
});

test('route gratuite au même endroit : rien n’est compté', () => {
  expect(calcul(trace([point('Mâcon Sud'), point('Beaune Sud')], 'no'), MARDI)).toMatchObject({ sur: 0, eurKm: 0 });
});

test('gare connue mais couple sans prix : estimation au kilomètre', () => {
  const r = calcul(trace([point('Mâcon Sud'), [5.5, 46.6]]), MARDI);
  expect(r.sur).toBe(0);
  expect(r.eurKm).toBeGreaterThan(1);
});

test('tarifs horaires : A14 réduite en semaine, plein tarif le week-end et les jours fériés', () => {
  const a14 = T.ouvrages.find((o) => o.creux), t = trace([point('Montesson')]);
  expect(calcul(t, new Date(2026, 11, 29, 11)).sur).toBe(a14.creux);
  expect(calcul(t, new Date(2026, 11, 29, 18)).sur).toBe(a14.base);
  expect(calcul(t, new Date(2027, 0, 2, 11)).sur).toBe(a14.base);
  expect(calcul(t, new Date(2027, 2, 29, 11)).sur).toBe(a14.base);      // lundi de Pâques
});

test('A79 : deux portiques à la suite = tarif de transit, un seul = tarif de bretelle', () => {
  const o = point('Le Montet Ouest'), e = point('Le Montet Est');
  expect(calcul(trace([o, e]), MARDI).sur).toBe(T.duo['Le Montet'].T);
  expect(calcul(trace([o]), MARDI).sur).toBe(T.duo['Le Montet'].O);
});

test('Duplex A86 : prix selon l\'entrée (Rueil, Vaucresson par l\'A13, Vélizy)', () => {
  const io = T.ouvrages.findIndex((o) => o.a86), gare = (lat) => T.points.filter((p) => p[4] === io).sort((a, b) => Math.hypot(a[0] - 2.152, a[1] - lat) - Math.hypot(b[0] - 2.152, b[1] - lat))[0];
  const [rueil, vaucresson, velizy] = [48.8699, 48.8324, 48.7828].map(gare), l = T.a86.find((r) => r[0] === 'Mardi' && r[1] === 'non' && r[2] === '11H');
  const eur = (k) => parseFloat(l[k].replace(',', '.')), prix = (...g) => calcul(trace(g), MARDI).sur;
  expect(prix(vaucresson)).toBe(eur(7));
  expect(prix(rueil, vaucresson)).toBe(eur(5));
  expect(prix(velizy)).toBe(eur(9));
});
