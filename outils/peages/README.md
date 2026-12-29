# Grille des péages

Prix des péages d'un trajet en **voiture (classe 1), sans badge ni abonnement**, à partir des grilles officielles des
autoroutes et des gares relevées dans OpenStreetMap.

> Utilisée par le site (`js/peages.js`) et par l'écran de la voiture (`android/…/coeur/Peages.kt`). Toute modification du calcul se
> fait dans les deux : `node android/outils/parite.mjs`, puis les tests Android, vérifient qu'ils donnent les mêmes prix.

| Fichier | Rôle |
|---|---|
| `../../peages.json` | la grille finale, **générée** : ne jamais la modifier à la main |
| `maj.py` | la commande qui la construit, la contrôle et la compare à la précédente |
| `../../js/peages.js` | le calcul du prix d'un tracé |
| `tester.mjs` | contrôle sur de vrais trajets |
| `donnees/` | ce qui se corrige à la main (voir plus bas) |
| `sources/` | grilles téléchargées et `rapport.md` (hors Git) |

## Méthode

1. GraphHopper donne le tracé, ses portions payantes (`toll`) et le nom des routes (`street_ref`).
2. Une gare est retenue si sa cabine ou son portique OpenStreetMap est à **3 m au plus du tracé** et à moins de 1,5 km d'une
   portion payante. Chaque voie et chaque sens ayant sa cabine, la chaussée d'en face et la route gratuite d'à côté ne comptent pas.
3. Les gares sont lues dans l'ordre du trajet :
   - **ticket** : deux gares du même réseau → prix entrée → sortie ;
   - **barrière ou portique à prix fixe** (dont le flux libre) → son prix ;
   - **ouvrage** (pont, tunnel, viaduc) → son prix, selon la date, l'heure ou le sens quand il en dépend.
4. Une portion payante sans prix connu est estimée au kilomètre (`eurKm`, à afficher « ≈ »). Aucune gare franchie : 0 €.

## Mettre à jour les tarifs (chaque année, début février)

Les péages changent le **1er février** (tunnels du Mont-Blanc et du Fréjus : 1er janvier). Il faut Python 3, Node et
`pdftotext` (paquet `poppler-utils`).

1. Télécharger à la main les deux grilles PDF « TTC » de **Sanef** et de **SAPN** (site de Sanef, rubrique tarifs) et les
   enregistrer sous `outils/peages/sources/sanef.pdf` et `outils/peages/sources/sapn.pdf`.
   Les autres (APRR, AREA, ASF, Cofiroute, Escota, Arcos, A86) sont téléchargées par la commande.
2. Relever les prix qui n'existent dans aucun fichier et mettre à jour **le prix, la source et la date** :
   - `donnees/prix-manuels.json` et `donnees/concessions.json` : A28, A40, A41, A43, A63, A65, A69, A79, A88, A150
     (arrêté tarifaire publié au Journal officiel fin janvier, ou site du concessionnaire) ;
   - `donnees/ouvrages.json` : viaduc de Millau, ponts, tunnels.
3. Lancer, depuis la racine du dépôt :
   ```bash
   python3 outils/peages/maj.py
   ```
   Rien n'est écrit tant qu'il reste un point à vérifier. Le rapport complet est dans `outils/peages/sources/rapport.md`.

   | Message | Que faire |
   |---|---|
   | `ERREUR … prix « … » introuvable` | la gare a changé de nom dans la grille : corriger la référence dans le fichier indiqué |
   | `ERREUR grille … prix lus, … attendus` | fichier tronqué ou présentation modifiée : retélécharger, sinon adapter la lecture dans `maj.py` |
   | `tarif du …, antérieur au 1er février` | prix pas encore relevé, ou grille de l'année pas encore publiée |
   | `variation anormale`, `bretelle … → …` | contrôler ce prix dans la grille officielle |
   | `gare sans tarif` | la relier dans `noms-gares.json` ; un parking ou une route privée est sans objet |
4. Quand tout ce qui reste a été relu : `python3 outils/peages/maj.py --sans-reseau --accepter`
   (une erreur, elle, bloque toujours).
5. Contrôler, relire les écarts (une hausse de quelques pour cent est normale), puis enregistrer les nouveaux prix de référence :
   ```bash
   node outils/peages/tester.mjs
   node outils/peages/tester.mjs --accepter
   npx playwright test tests/peages.spec.js
   ```
6. Faire un commit de `peages.json` et de `outils/peages/donnees/`. Le site est à jour dès que c'est sur `main` ; l'application
   Android contient sa propre copie de la grille : lancer à la main l'action GitHub « Android » (un changement de tarifs seul ne la
   déclenche pas), puis déposer le fichier produit sur Google Play.

## Nouveaux tronçons ou nouvelles gares (à chaque reconstruction du graphe)

Utiliser **le même extrait OpenStreetMap que le graphe**, pour que cabines et tracés coïncident. Il faut `osmium`
(paquet `osmium-tool`) :

```bash
python3 outils/peages/maj.py --osm france.osm.pbf
```

La commande relit toutes les gares et signale :

- `tronçon payant A… : x → y km` : autoroute ouverte, prolongée, devenue gratuite, ou modifiée dans OpenStreetMap ;
- `réseau payant sans gare` : aucune cabine ni portique, le passage serait compté 0 €. Ajouter le point, posé sur la chaussée
  (un par sens), dans `points-ajoutes.json`, et si possible dans OpenStreetMap ;
- `gare sans tarif` : gare nouvelle ou renommée, à relier dans `noms-gares.json` (ticket) ou `prix-par-gare.json` (prix fixe) ;
- `correction sans gare` : cabine déplacée ou supprimée, reprendre ses coordonnées dans `positions.json`.

Puis, une fois le nouveau graphe en service (ou avec `GH=http://localhost:8989` pour un graphe en essai) :

```bash
node outils/peages/tester.mjs           # trajets de référence, aller et retour
node outils/peages/tester.mjs --masse   # trajets dans toute la France : liste les gares sans prix
```

Le contrôle `--masse` part à 3 km des gares : quelques trajets sans prix sont normaux (départ après la gare d'entrée). Une
même gare qui revient souvent est à corriger.

## Fichiers de `donnees/`

| Fichier | Contenu |
|---|---|
| `noms-gares.json` | nom OpenStreetMap → noms dans les grilles |
| `prix-par-gare.json` | barrières à prix fixe, d'après leur nom |
| `positions.json` | cas où le nom ne suffit pas (pleine voie ou bretelle, cabine sans nom), d'après la position |
| `prix-si-seule.json` | gare à ticket franchie sans deuxième gare |
| `points-ajoutes.json` | gares absentes d'OpenStreetMap |
| `ouvrages.json` | ponts, tunnels, viaducs, tarifs selon la date ou l'heure |
| `concessions.json` | grilles à ticket recopiées à la main |
| `prix-manuels.json` | prix isolés, chacun avec source et date |
| `synthese_par_route.csv` | prix moyen au km par route, pour les estimations « ≈ » |
| `essais.json` | trajets de référence et prix attendus |
| `gares-osm.json`, `troncons-osm.json`, `gares-sans-tarif.json` | générés par `maj.py`, servent à repérer les changements |

Un prix s'écrit sous forme de **référence**, pour suivre tout seul la grille de l'année suivante :
`cof:ANGERS|cof:NANTES` (case d'une grille : `aprr`, `asf`, `cof`, `esc`, `snf`, `sapn`), `ouvert:GENAY` (système ouvert
APRR et AREA), `isole:SURVILLIERS` (prix hors tableau des PDF), `manuel:necy` (`prix-manuels.json`).

## Limites connues

- Sans tarif fiable, donc estimés : Argentan – Sées, Vienne – Auberives, trajets internes à la Maurienne, A28 enchaînée avec
  l'A11 ou l'A81.
- Sources à remplacer par une grille officielle : A69 (presse) et tunnel Prado Sud.
- Tarifs badge, abonnement, covoiturage et autres classes de véhicules : non gérés.

Sources : [APRR et AREA sur data.gouv.fr](https://www.data.gouv.fr/datasets/tarifs-autoroutes-aprr) (Licence Ouverte 2.0),
VINCI Autoroutes, Sanef et SAPN, arrêté tarifaire du 28/01/2026 (Journal officiel du 30/01/2026), ALIAE, ATMB, SFTRF ;
gares © contributeurs OpenStreetMap (ODbL).
