# ⚡ LaWatture

Préparez et suivez vos trajets en véhicule électrique : calcul d'itinéraire avec coût des péages, puis suivi live avec bornes de recharge, prévision de batterie et suggestion d'arrêts.

Application 100 % statique (HTML/CSS/JS, aucun backend propre), installable en PWA sur mobile. Seul le calcul d'itinéraire s'appuie sur un serveur GraphHopper auto-hébergé.

---

## Architecture — Hub & Spoke

Un portail central aiguille vers deux applications indépendantes, connectées entre elles via `localStorage` :

```
                    ┌─────────────────────┐
                    │   index.html (Hub)  │
                    └──────────┬──────────┘
                               │
              ┌────────────────┴────────────────┐
              ▼                                  ▼
   ┌──────────────────────┐           ┌──────────────────────┐
   │   georouter.html      │  ──JSON──▶│   roadbook.html       │
   │   Calcul d'itinéraire │           │   Suivi live du trajet│
   └──────────────────────┘           └──────────────────────┘
```

Les deux applications ne se connaissent pas dans leur code métier : le pont se fait uniquement via une clé `localStorage` commune (`current_route_data`), qui transporte soit un JSON GraphHopper, soit un GPX brut.

Elles partagent aussi, par la même origine, la base IndexedDB `IRVEDatabase` (bornes IRVE + communes) : si l'une l'a déjà téléchargée, l'autre la réutilise.

### Format d'échange JSON

Un seul format JSON est lu et écrit par les deux applications : la **réponse GraphHopper brute** (`paths[0]` : points, instructions, details), enrichie de deux blocs optionnels :

- `georouter` : `{ version, waypoints: [{ kind: 'start'|'stop'|'pass'|'end', name, lat, lon, distKm }] }` — permet à GeoRouter de rééditer l'itinéraire et à Roadbook de retrouver les étapes de recharge (rapprochées de la station IRVE la plus proche, ≤ 150 m).
- `roadbook` : réglages véhicule, plan de charge (SoC arrivée/départ, durées de charge par étape) et totaux, ajoutés par l'export de Roadbook VE. À la réédition dans GeoRouter, seuls les réglages véhicule sont conservés.

Les fichiers GPX (`<trkpt>`) et GeoJSON (`LineString`) sont aussi acceptés par Roadbook, mais sans instructions de guidage ni durées (vitesse moyenne réglable utilisée à la place).

---

## Les trois pages

### 🏠 `index.html` — Portail
Point d'entrée : tracer un nouvel itinéraire (GeoRouter), importer une trace existante (GPX / JSON / GeoJSON), ouvrir directement Roadbook VE, ou **reprendre le dernier trajet** (carte affichée dès qu'une trace a été chargée dans Roadbook VE).

### 🗺️ `georouter.html` — Calcul d'itinéraire
- Calcul via **GraphHopper auto-hébergé** (`https://api.lawatture.fr`), profil `car`, instructions en français, details `street_ref` et `toll`
- Autocomplete d'adresses : Photon ou Base Adresse Nationale (au choix dans les réglages) ; départ = position GPS si non renseigné
- Départ / arrivée / étapes par recherche ou clic carte, marqueurs déplaçables, inversion du trajet
- Étapes intermédiaires réordonnables par glisser-déposer, chacune typée **étape** (arrêt) ou **point de passage**
- Réglages persistés : vitesse maximale, éviter les péages, éviter les grands axes → traduits en `custom_model` GraphHopper (mode flexible, `ch.disable`)
- **Coût des péages calculé depuis la réponse GraphHopper** (voir *Calcul des péages* ci-dessous), portions payantes surlignées en magenta
- Clic sur le tracé (ou à côté) : distance depuis l'étape précédente + ajout d'une étape à sa place, avec recalcul
- Calque **bornes IRVE** (≥ 50 kW / < 50 kW), chargé à la demande, rendu Canvas limité à la zone visible ; une borne peut être ajoutée comme départ, arrivée ou étape
- Détail du trajet par tronçon (distance, durée, commune de chaque étape)
- Import JSON (réédition), export GPX / JSON, envoi direct vers Roadbook VE

### ⚡ `roadbook.html` — Roadbook VE
- Trois modules, en boucle sur le bouton central :
  - **Stations** : bornes le long du tracé (filtres opérateur, puissance mini, rayon, nombre de PDC, km mini avant la 1ʳᵉ borne), disponibilité en direct Qualicharge, détail par point de charge, liens navigation GPS / Google Maps
  - **Guidage** : instructions de conduite à venir (icônes de manœuvre, code couleur selon la distance)
  - **Trajet** : vue d'ensemble étapes + arrivée, distance, heure et SoC prévus
- **Suivi GPS** : recollage sur le tracé, lissage du pointeur et du cap, **boussole à 3 positions** en guidage / simulation : nord en haut, le long du tracé en 2D, le long du tracé en 3D (vue inclinée) ; une rotation à deux doigts garde l'orientation choisie à la main jusqu'au prochain appui sur la boussole. **Recadrer** alterne entre le trajet complet et le tronçon jusqu'à la prochaine étape (ou l'arrivée), zoom selon la vitesse, préchargement des tuiles en avant, écran maintenu allumé (Wake Lock)
- **Mode simulation** (30, 50, 90, 110, 130, 220, 330 ou 550 km/h, appui pour changer) pour tester sans rouler
- **Annonces vocales** des manœuvres (Réglages › Suivi en route) : synthèse vocale du navigateur, une annonce lointaine (2 km sur voie rapide, 1 km sur route, 400 m en ville) et une proche (≈ 12 s avant), en suivi GPS comme en simulation, quand la trace contient des instructions
- **Disponibilités Qualicharge rafraîchies automatiquement** toutes les 10 min pendant le suivi GPS (bouton ↻ pour forcer)
- **Affichage de la trace** : comme les applis de navigation du marché, la trace est effacée derrière le curseur en suivi GPS et en simulation (on ne voit que ce qu'il reste à rouler) ; hors suivi et pendant un détour, elle est entière. Coupure faite par le GPU (`line-gradient` sur des tronçons de 10 km, précision de l'ordre du mètre, sans saut)
- **Transparence des tracés** : bouton compact (niveaux 100 / 70 / 40 / 15 % et curseur fin), dans GeoRouter (itinéraire et péages) et Roadbook VE (trace et détour) ; revient à 100 % à chaque ouverture
- **Détours et retour à la trace** (`detour.js`) : la trace reste la référence du voyage et n'est jamais modifiée. Un détour (bouton ↪ de la carte : recherche d'une adresse ou d'un commerce ; appui long sur la carte ; « ↪ Y aller » sur une station) est calculé par GraphHopper et affiché en violet, avec guidage et annonces vocales. À l'arrivée, « Reprendre la route » (ou simplement repartir) calcule le retour vers la trace, **toujours en avant** : 3 points candidats (+2, +5, +10 km), on garde la meilleure heure d'arrivée. Une fois de retour sur la trace, le détour s'efface. En cas d'**écart non prévu** (sortie ratée, route barrée), après 25 s hors de la trace en suivi GPS, le retour est calculé automatiquement ou proposé (Réglages › Suivi en route). Sans réseau : flèche et distance à vol d'oiseau, bouton vers l'appli GPS. Le détour en cours survit à une fermeture de l'app (3 h). La simulation suit aussi le détour, pour tester sans rouler
- **Reprise de la dernière trace** : la trace chargée est gardée dans IndexedDB ; si l'app est fermée (Android en arrière-plan, rechargement), elle est rechargée automatiquement à la réouverture (moins de 12 h), sinon un bouton « Reprendre » est proposé
- **Prévision de SoC** par **modèle d'énergie** (voir *Modèle de consommation* ci-dessous) : conso de référence à 90 km/h, ajustée selon la vitesse prévue et le relief de chaque tronçon, puis corrigée par un facteur mesuré à partir des relevés de SoC
- **Profils véhicule** : chaque véhicule garde sa capacité utile, sa conso à 90 km/h, sa masse, sa puissance de recharge et le **facteur appris** pendant les trajets ; on passe de l'un à l'autre par une liste. À la création, la conso WLTP suffit (conso à 90 km/h ≈ WLTP × 1,1). Un bouton **« Intégrer à la conso à 90 km/h »** reporte le facteur appris dans la conso de référence
- **Sauvegarde du suivi** : relevés de SoC, facteur mesuré et compteur GPS sont enregistrés pour la trace en cours ; si l'application est fermée (Android en arrière-plan, rechargement), un bandeau propose de **reprendre le suivi** à la réouverture de la même trace (moins de 12 h)
- **Stratégie de recharge** : SoC cible, SoC d'arrivée aux arrêts et à destination, mode Auto (charge juste nécessaire) ou Fixe ; fin de charge réglable étape par étape ; modèle de charge à puissance constante jusqu'à 80 % puis réduite
- **Suggestion automatique des arrêts** : programmation dynamique sur les stations du tracé, minimisant charge + temps fixe par arrêt + détours + pénalité des petits sites
- **Module OBD** (dongle ELM327 Bluetooth LE, Web Bluetooth) : lecture du SoC BMS (réglé pour **Fiat 500e 2020+**), calage sur le tableau de bord, estimation de la capacité et du SoH
- Export JSON du plan de charge (format commun ci-dessus)
- Fonctionne hors-ligne une fois la trace et les bases chargées (Service Worker + IndexedDB)
- Réception de trace via `localStorage` (GeoRouter / portail) ou partage natif Android (Web Share Target)

---

## Design system

Les trois pages partagent un même langage visuel :

| | Clair | Sombre |
|---|---|---|
| Fond | `#FFFFFF` | `#0B0B0E` |
| Accent | `#0B72E7` | `#4FA3FF` |

- **Typographie** : Space Grotesk (titres, chiffres clés) + Inter (texte courant) + JetBrains Mono (logs, données tabulaires)
- **Thème** automatique selon les préférences système (`prefers-color-scheme`), pas de bouton manuel
- **Feuille du bas** posée sur la carte (GeoRouter et Roadbook VE, `LW.sheet` dans `carte.js`) : positions basse / milieu / haute (+ cachée dans Roadbook VE), glissement fluide sans redimensionner la carte, geste rapide pour passer à la position suivante, liste remontée en haut → glisser vers le bas descend la feuille. Au repos, la carte reçoit la hauteur de la feuille comme marge : recadrages, étiquettes et curseur de guidage restent dans la partie visible. En navigation, la feuille descend en position basse au lancement du suivi et au recentrage (bouton GPS), et se remonte librement entre-temps. En paysage, panneau latéral de largeur fixe
- **Menus de carte** (calques, transparence, colonne « burger ») : composant commun (`LW.menu` / `LW.lightDismiss`), fermés par un appui à côté (qui n'agit pas sur la carte), Échap ou un glissement de carte ; plus de repli automatique minuté
- Logo : pin de navigation + éclair, cohérent sur le filigrane du portail et les icônes PWA

---

## 💶 Calcul des péages

Le coût est calculé **entièrement à partir de la réponse GraphHopper**, sans appel réseau supplémentaire :

1. `path.details.toll` (payant ou non) et `path.details.street_ref` (numéro de route) sont fusionnés en intervalles où le statut péage et le numéro sont constants.
2. Pour chaque intervalle payant, le tarif est lu dans **`synthese_par_route.csv`** (séparateur `;`, colonnes `numero_route`, `cout_km`, `cout_total`, `type_tarif`, `ouvrage_identifie`) :
   - `type_tarif = lineaire` : coût = km parcourus × `cout_km`
   - `type_tarif = forfait` (ponts / tunnels : Millau, Mont-Blanc, Tancarville…) : `cout_total` appliqué une fois par franchissement (un aller-retour compte deux passages)
   - seul `toll = all` est payant : `hgv` (payant pour les poids lourds seulement), `no` et `missing` (pas d'information) sont gratuits pour une voiture
3. Les numéros sont normalisés (`A 13` = `A13`) ; les entrées composées (`A40/A42`) sont ignorées. Un tronçon payant sans numéro ou sans tarif connu compte 0 € et est signalé dans le détail / les logs.

Le total affiché est arrondi à l'euro supérieur. Avec « Éviter les péages », un éventuel coût résiduel reste affiché (l'évitement n'est qu'une pénalité dans le calcul d'itinéraire). Les mêmes segments servent au coût et à la surbrillance magenta sur la carte.

La couche **« Routes payantes (Péages) »** du menu calques (`troncons_filtres.geojson`) est purement visuelle : elle n'intervient plus dans le calcul.

---

## 🔋 Modèle de consommation (Roadbook VE)

L'énergie de chaque tronçon de la trace est calculée à partir de quatre réglages du véhicule (capacité utile, conso à 90 km/h, puissance de recharge, masse) :

- **Vitesse** : `conso(v) = conso_90 × (0,55 + 0,45 × (v / 90)²)` — la part aérodynamique croît avec le carré de la vitesse (ex. 18 kWh/100 km à 90 → ≈ 26,8 à 130). La vitesse de chaque tronçon vient des durées de l'itinéraire GraphHopper ; à défaut (GPX), de la vitesse moyenne réglée.
- **Relief** : montée = `masse × g × Δh / 0,9` ; descente = récupération de 60 % de l'énergie potentielle. Les altitudes sont lissées sur ±150 m pour ne pas compter le bruit du modèle de terrain. Elles viennent de la 3ᵉ coordonnée du JSON GraphHopper (GeoRouter demande `elevation: true`) ou des balises `<ele>` d'un GPX. Sans altitudes, le relief est ignoré.
- **Facteur de correction mesuré** : les relevés de SoC (manuels ou OBD) sont comparés au compteur d'énergie du modèle. La pente (moindres carrés sur les 50 derniers km) donne un facteur réel / modèle, mélangé au facteur connu avant selon la distance mesurée. Il absorbe le vent, la température, le chauffage, le style de conduite ou une conso de référence mal réglée, sans qu'une montée déjà passée rende pessimiste la prévision d'une portion plate. Il est conservé après une recharge.
- Les détours trace → borne sont comptés au plat, à la vitesse de détour réglée ; pour les stations choisies comme **étapes**, la vraie distance et la vraie durée par la route (GraphHopper, mises en cache) remplacent l'estimation à vol d'oiseau (🛣 dans la liste).
- L'**écart hors trace** mesuré par le compteur GPS est compté au plat à la vitesse de détour réglée (et non plus à 90 km/h). Pendant un détour, l'énergie qu'il **reste** à rouler sur le détour (vitesses et relief du trajet calculé), moins celle de la portion de trace court-circuitée, est retirée des prévisions de SoC et du plan de recharge.
- **Par véhicule** : le facteur appris est mémorisé dans le profil du véhicule et sert de point de départ au trajet suivant. Changer de véhicule met de côté les relevés en cours (retrouvés en revenant au véhicule). Modifier à la main la conso à 90 km/h efface le facteur appris, devenu sans objet ; « Intégrer à la conso à 90 km/h » le reporte au contraire dans la référence, qui repart à ×1,00.

Si le serveur GraphHopper n'a pas de modèle de terrain (erreur « Elevation not supported »), GeoRouter recalcule sans altitude et ne la redemande qu'à la prochaine ouverture de l'app.

---

## Stack technique

- **Cartographie** : [MapLibre GL JS](https://maplibre.org/) (rendu vectoriel WebGL), tuiles vectorielles [OpenFreeMap](https://openfreemap.org/) (schéma OpenMapTiles, sans clé). Styles LaWatture jour / nuit dans `styles/` : fond Positron / Dark Matter, routes du style « OSM OpenMapTiles » de MapTiler retravaillées (hiérarchie, contraste), bascule automatique selon le thème système. `carte.js` fournit aux deux pages une petite API commune de type Leaflet ([lat, lng], niveaux de zoom habituels)
- **Fond optionnel OpenStreetMap** : style Liberty d'OpenFreeMap (mêmes tuiles que le fond LaWatture, donc même cache et même préparation hors ligne), avec commerces et services. Choix manuel et mémorisé : menu des calques dans GeoRouter, bouton 🗺 sur la carte dans Roadbook VE. Toucher un point d'intérêt propose de l'ajouter à l'itinéraire (GeoRouter) ou d'y aller en détour avec retour à la trace (Roadbook VE). Les points d'intérêt apparaissent à partir d'un zoom de quartier.
- **Itinéraire** : [GraphHopper](https://www.graphhopper.com/) auto-hébergé (`api.lawatture.fr`)
- **Géocodage** : [Photon](https://photon.komoot.io/) / [Base Adresse Nationale](https://adresse.data.gouv.fr/) ; communes via [geo.api.gouv.fr](https://geo.api.gouv.fr/)
- **Bornes de recharge** : fichier IRVE statique de [data.gouv.fr](https://www.data.gouv.fr/fr/datasets/infrastructures-de-recharge-pour-vehicules-electriques-donnees-ouvertes/) + disponibilité dynamique [Qualicharge](https://www.data.gouv.fr/dataservices/api-qualicharge/)
- **Parsing CSV** : [PapaParse](https://www.papaparse.com/)
- **Stockage local** : IndexedDB (bases IRVE et communes, liste des opérateurs, dernière trace chargée), `localStorage` (transfert de trace, réglages, profils véhicule, étapes par trace, suivi batterie en cours, calage OBD)
- **OBD** : Web Bluetooth (Chrome Android, Bluefy sur iPhone)
- **PWA** : Service Worker (cache hors-ligne + réception de partage Android), Web App Manifest

Aucune dépendance de build : chaque page est un fichier HTML autonome, à héberger tel quel (GitHub Pages, ou tout hébergement statique).

---

## Structure du dépôt

```
index.html                    Portail
georouter.html                Calcul d'itinéraire
roadbook.html                 Suivi live
manifest.json                 Manifeste PWA (dont share_target Android)
sw.js                         Service Worker
carte.js / carte.css          Couche carte commune (MapLibre) : carte, marqueurs, popups, tracés, contrôles
detour.js                     Détours et retour à la trace (Roadbook VE)
commun.js                     Fonctions partagées : échappement HTML, distance, commune au point donné, format des lignes IRVE
styles/                       Styles de carte jour / nuit + sprites (icônes) ; styles/outils/ : scripts de génération
icon-192.png / icon-512.png   Icônes PWA
synthese_par_route.csv        Tarifs de péage par autoroute (calcul du coût)
troncons_filtres.geojson      Surcouche visuelle des routes payantes (GeoRouter)
operateurs_principaux.csv     Opérateurs de recharge mis en avant (colonne "nom")
icons/dark/ , icons/light/    Pictogrammes de manœuvre (Roadbook)
```

---

## Déploiement (GitHub Pages)

1. Poussez tous les fichiers ci-dessus **à la racine** du dépôt (pas de sous-dossier, sauf `icons/` et `styles/`)
2. Paramètres du dépôt → **Pages** → branche `main`, dossier `/ (root)`
3. Le site est servi à `https://<utilisateur>.github.io/<repo>/` — tous les liens internes sont en chemins relatifs, donc indépendants du nom du dépôt

### À savoir
- Le serveur GraphHopper (`GRAPHHOPPER_BASE_URL` dans `georouter.html`) doit accepter les requêtes CORS depuis le domaine d'hébergement et avoir le mode flexible activé (`custom_model`, `pass_through`)
- Si vous modifiez un fichier, incrémentez `CACHE_NAME` dans `sw.js` pour forcer le rafraîchissement du cache chez les utilisateurs déjà installés
- Au premier lancement, Roadbook VE télécharge la base IRVE (rafraîchie après 7 jours) et la base des communes, stockées en IndexedDB
- `cache.addAll()` échoue en bloc si un seul fichier de `APP_SHELL` est introuvable : gardez cette liste synchronisée avec le dépôt
- Le serveur GraphHopper doit idéalement avoir un modèle de terrain configuré (`graph.elevation.provider`) pour que le relief soit pris en compte

---

## Limitations connues

- Le coût des péages est une estimation basée sur un tarif moyen par autoroute (pas de granularité par gare de péage individuelle)
- Il dépend de la qualité des tags `toll` et `ref` d'OpenStreetMap dans les données GraphHopper : un tronçon mal étiqueté est compté à 0 €
- La prévision de SoC repose sur un modèle physique simplifié (part aérodynamique et rendements fixes, pas de météo) corrigé par les relevés manuels ou OBD ; la courbe de charge reste simplifiée (puissance constante jusqu'à 80 %)
- Le module OBD n'est validé que pour la Fiat 500e 2020+ (adresses BMS spécifiques)
- La disponibilité Qualicharge dépend de la remontée des opérateurs (certains points restent « INCONNU »)
