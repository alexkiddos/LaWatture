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
Point d'entrée : tracer un nouvel itinéraire (GeoRouter), importer une trace existante (GPX / JSON / GeoJSON) ou ouvrir directement Roadbook VE.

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
- **Suivi GPS** : recollage sur le tracé, lissage du pointeur et du cap, zoom selon la vitesse, préchargement des tuiles en avant, écran maintenu allumé (Wake Lock)
- **Mode simulation** (1×, 2×, 3×, 5×) pour tester sans rouler
- **Prévision de SoC** : à partir de la capacité utile, de la conso par défaut et des relevés de SoC saisis en route ; la conso réelle est mesurée par régression sur les 50 derniers km (compteur GPS, détours compris)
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
- **Bottom sheet** à 3 positions (basse / milieu / haute) sur GeoRouter et Roadbook VE, glissable ; en paysage, panneau latéral de largeur fixe
- Logo : pin de navigation + éclair, cohérent sur le filigrane du portail et les icônes PWA

---

## 💶 Calcul des péages

Le coût est calculé **entièrement à partir de la réponse GraphHopper**, sans appel réseau supplémentaire :

1. `path.details.toll` (payant ou non) et `path.details.street_ref` (numéro de route) sont fusionnés en intervalles où le statut péage et le numéro sont constants.
2. Pour chaque intervalle payant, le tarif est lu dans **`synthese_par_route.csv`** (séparateur `;`, colonnes `numero_route`, `cout_km`, `cout_total`, `type_tarif`, `ouvrage_identifie`) :
   - `type_tarif = lineaire` : coût = km parcourus × `cout_km`
   - `type_tarif = forfait` (ponts / tunnels : Millau, Mont-Blanc, Tancarville…) : `cout_total` appliqué une seule fois par franchissement
3. Les numéros sont normalisés (`A 13` = `A13`) ; les entrées composées (`A40/A42`) sont ignorées. Un tronçon payant sans numéro ou sans tarif connu compte 0 € et est signalé dans le détail / les logs.

Le total affiché est arrondi à l'euro supérieur. Les mêmes segments servent au coût et à la surbrillance magenta sur la carte.

La couche **« Routes payantes (Péages) »** du menu calques (`troncons_filtres.geojson`) est purement visuelle : elle n'intervient plus dans le calcul.

---

## Stack technique

- **Cartographie** : [Leaflet](https://leafletjs.com/), tuiles OpenStreetMap.de
- **Itinéraire** : [GraphHopper](https://www.graphhopper.com/) auto-hébergé (`api.lawatture.fr`)
- **Géocodage** : [Photon](https://photon.komoot.io/) / [Base Adresse Nationale](https://adresse.data.gouv.fr/) ; communes via [geo.api.gouv.fr](https://geo.api.gouv.fr/)
- **Bornes de recharge** : fichier IRVE statique de [data.gouv.fr](https://www.data.gouv.fr/fr/datasets/infrastructures-de-recharge-pour-vehicules-electriques-donnees-ouvertes/) + disponibilité dynamique [Qualicharge](https://www.data.gouv.fr/dataservices/api-qualicharge/)
- **Parsing CSV** : [PapaParse](https://www.papaparse.com/)
- **Stockage local** : IndexedDB (bases IRVE et communes, liste des opérateurs), `localStorage` (transfert de trace, réglages, étapes par trace, calage OBD)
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
icon-192.png / icon-512.png   Icônes PWA
synthese_par_route.csv        Tarifs de péage par autoroute (calcul du coût)
troncons_filtres.geojson      Surcouche visuelle des routes payantes (GeoRouter)
operateurs_principaux.csv     Opérateurs de recharge mis en avant (colonne "nom")
icons/dark/ , icons/light/    Pictogrammes de manœuvre (Roadbook)
```

---

## Déploiement (GitHub Pages)

1. Poussez tous les fichiers ci-dessus **à la racine** du dépôt (pas de sous-dossier, sauf `icons/`)
2. Paramètres du dépôt → **Pages** → branche `main`, dossier `/ (root)`
3. Le site est servi à `https://<utilisateur>.github.io/<repo>/` — tous les liens internes sont en chemins relatifs, donc indépendants du nom du dépôt

### À savoir
- Le serveur GraphHopper (`GRAPHHOPPER_BASE_URL` dans `georouter.html`) doit accepter les requêtes CORS depuis le domaine d'hébergement et avoir le mode flexible activé (`custom_model`, `pass_through`)
- Si vous modifiez un fichier, incrémentez `CACHE_NAME` dans `sw.js` pour forcer le rafraîchissement du cache chez les utilisateurs déjà installés
- Au premier lancement, Roadbook VE télécharge la base IRVE (rafraîchie après 7 jours) et la base des communes, stockées en IndexedDB
- La liste `APP_SHELL` de `sw.js` référence encore `autoroutes_payantes_surcouche.geojson` (ancien pipeline) et n'inclut pas `synthese_par_route.csv` ni `troncons_filtres.geojson` : à corriger pour un calcul de péage fiable hors-ligne

---

## Limitations connues

- Le coût des péages est une estimation basée sur un tarif moyen par autoroute (pas de granularité par gare de péage individuelle)
- Il dépend de la qualité des tags `toll` et `ref` d'OpenStreetMap dans les données GraphHopper : un tronçon mal étiqueté est compté à 0 €
- La prévision de SoC repose sur des relevés manuels (ou OBD) et un modèle de charge simplifié
- Le module OBD n'est validé que pour la Fiat 500e 2020+ (adresses BMS spécifiques)
- La disponibilité Qualicharge dépend de la remontée des opérateurs (certains points restent « INCONNU »)
