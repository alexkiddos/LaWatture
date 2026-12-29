# LaWatture pour Android Auto

Application Android (Kotlin) avec deux écrans dans la voiture : l'écran central et le **combiné derrière le volant**.
Sur le téléphone, elle affiche le site complet ; les favoris, trajets enregistrés, options et véhicule qu'on y règle
sont repris dans la voiture.

## Combiné : ce que la voiture affiche

Deux sorties sont alimentées en même temps ; la voiture utilise celle qu'elle sait gérer.

| Combiné | Affichage | Fourni par |
|---|---|---|
| accepte une carte d'Android Auto | carte de nuit, tracé et voiture | `SessionCombine`, catégorie `FEATURE_CLUSTER` |
| n'accepte que les manœuvres | flèche, distance, route, sortie de rond-point | `Trajet` → `NavigationManager.updateTrip` |
| ne reçoit rien d'Android Auto | rien | limite du véhicule |

Règle Google NF-9 : le combiné ne montre que la carte et le tracé. La bulle de vitesse n'apparaît donc que sur
l'écran central. La voiture décide seule quand le combiné affiche la carte.

## Arrêts et recharges

Bouton liste, avant le départ et pendant le guidage : heure, batterie à l'arrivée et au départ, durée de chaque recharge,
disponibilité des points rapides (éclair coloré, libres / total) et, en fin de ligne, distance depuis l'étape précédente
puis depuis la position (« +37 km (68 km) »). Le titre résume l'arrivée : heure, distance totale, batterie, recharges.

En guidage, la tuile du bas parle de la **prochaine étape** : heure, temps et distance jusqu'à elle, son nom, la batterie
prévue (mode Électrique), pour une recharge la disponibilité de ses rapides (« 2/6 », éclair coloré si la voiture l'affiche),
et l'heure d'arrivée finale tant que ce n'est pas l'arrivée (« Creully · arrivée 00:06 »). En aperçu du trajet complet,
elle passe à l'arrivée finale. L'ordinateur de bord reçoit les deux destinations (`updateTrip`).
À la borne, le bandeau « Recharge jusqu'à … » ajoute la disponibilité. Si tous les rapides de la prochaine recharge
sont occupés (relevé toutes les 2 min), une alerte propose « Y aller » vers la borne rapide libre la plus proche
(`Moteur.verifierOccupee`), comme sur le site.
**Ajouter une étape** (les deux modes, avant le départ et en guidage) : recherche d'un lieu, placé sur le tracé à son point
le plus proche ; en guidage, le trajet est recalculé depuis la position. Le bouton liste est donc toujours affiché.
« Batterie actuelle » se règle au même endroit. « Ajouter une recharge » propose les bornes rapides du trajet, avec
distance restante, détour estimé, batterie à l'arrivée et disponibilité ; toucher un arrêt permet de changer le niveau visé (± 5 %)
ou de le retirer. Le trajet est alors recalculé ; changer le niveau visé ne demande aucun calcul d'itinéraire.

## Filtres et réseaux

Les filtres du téléphone (puissance, nombre de points, réseaux) s'appliquent aux listes et à la carte. Sans filtre de
puissance, seules les bornes d'au moins 50 kW sont montrées. Sur le trajet, les réseaux « Éviter » ne sont pas proposés
et les « Préférer » passent devant (★). Le bouton filtre permet de choisir une sélection « Mes réseaux » ou aucun filtre.
Le regroupement des réseaux est celui de `js/app.js`, comparé par `PariteTest`.

Android Auto accepte cinq écrans au plus par tâche, et pas de liste en cinquième : voir `placePourListe` dans `Ecrans.kt`.

## Affichage de la carte

L'écran « Affichage » de l'accueil choisit le fond (Standard, Carto, Liberty), le mode (Auto, Jour, Nuit) et l'affichage
des bornes. Sans réglage dans la voiture, celui du téléphone s'applique. Les bornes rapides apparaissent le long du tracé
(3 km au plus), sinon autour de la voiture, sur l'écran central seulement. Le combiné reste toujours en version nuit, comme Google le recommande pour les cartes
derrière le volant (« Use a dark theme on maps displayed in the cluster »).

## Disposition des écrans

Inspirée des grandes applis de navigation (planche de maquettes « LaWatture – parcours Android Auto »), dans les
limites des modèles d'Android Auto, qui placent eux-mêmes listes et bandeaux :
- accueil : « Rechercher » en première ligne, puis favoris (Domicile, Travail…), bornes, batterie, trajets enregistrés,
  récents ; seul bouton en haut : Réglages ;
- choix de l'itinéraire : durée de chaque variante en bulle sur son tracé (carte.js, `placerDurees`) ;
- recherche : le lieu choisi ouvre l'aperçu à la place de la recherche (pile plus courte : la liste des arrêts et ses
  ajouts restent possibles) ; un même lieu rendu deux fois par Photon n'est montré qu'une fois ;
- guidage : en haut, Arrêts, Affichage (fond de carte, jour / nuit, trafic, vigilance, bornes, appliqués aussitôt) et Fin
  (Revenir, Recalculer, Affichage, Fin hors du tracé) ; colonne de droite (4 boutons au plus) : déplacer, voix, vue
  (suivi → jusqu'à la prochaine étape → trajet complet, comme le site ; sans étape : suivi ↔ trajet complet), boussole (suivi 3D cap en haut ou 2D nord en haut, réglage partagé avec la
  boussole du site) ; en mode déplacement : déplacer, zoom +, zoom −, recentrer. Bulle de vitesse aux mêmes dimensions que
  le site (cercle de 74 px, panneau de 40 px) ;
- carte agrandie à une échelle d'au moins 1,3, sur l'écran central et le combiné (carte.js, `ECHELLE`) : les écrans de
  voiture à 160 dpi (et le DHU) faisaient dessiner MapLibre à l'échelle 1, vue lointaine et noms minuscules. En suivi,
  la vue ne recule vraiment qu'au-delà de 60 km/h ; la voiture est vers 83 % de la hauteur (78 % sur le combiné, avec
  un léger recul en plus), comme Google Maps.

## Réglages dans la voiture

Bouton « Réglages » de l'accueil : **Mode** (Guidage / Électrique), **Options du trajet** (péages évités,
vitesse maximale), **Véhicule** et température (mode Électrique), **Voix**, **Affichage** (fond de carte,
jour / nuit, info trafic, travaux, zones de vigilance, bornes, filtres). Chaque réglage reprend celui du téléphone tant qu'il n'a pas été
changé dans la voiture ; changé ensuite sur le téléphone, c'est le téléphone qui l'emporte (`Moteur.synchroniser`).
« Reprendre les réglages du téléphone » oublie tout ce qui a été changé dans la voiture. Les options s'appliquent au
prochain calcul : l'aperçu en cours est recalculé, un guidage en cours garde son tracé jusqu'au prochain recalcul.

## Info trafic

Mêmes données et mêmes règles que le site : `trafic.json` (Bison Futé, branche `data`), relu toutes les 5 min au plus
au fil des positions, ignoré s'il a plus de 45 min. Sur l'écran central, seulement les événements du tracé (suivi ou
variante choisie), une icône ronde par cas (`assets/trafic/`, choisie par `js/trafic.js`, partagé avec le site), sans
portion de route colorée ; rien sans tracé ; le combiné n'en montre aucun (règle NF-9).
Les variantes du trajet résument « ⚠ 1 bouchon · 2 zones de travaux ». En guidage, pastille du prochain événement à
moins de 30 km en haut à gauche de la carte (icône du cas et texte), annonce « Attention, bouchon dans 2 kilomètres » une fois, sans couper une
consigne en cours. « Affichage » : **Info trafic** (Affichée / Masquée), seul réglage pour toute l'info Bison Futé. Sans réglage dans la voiture, ceux du téléphone s'appliquent (Options du trajet → Affichage en
conduite) ; changés sur le téléphone, ce sont eux qui l'emportent. Logique dans `coeur/Trafic.kt`, testée par
`TraficTest`.

## Zones de vigilance

Même fichier et mêmes règles que le site (`vigilance.json`, voir le README principal) : des zones, jamais l'emplacement
d'un radar. Lu une fois (`Moteur.actualiserVigil`). Sur l'écran central, la page (`assets/auto/carte.js`, avec
`js/vigilance.js`) pose un pictogramme (panneau de vitesse cerclé d'orange, ou « ! » orange) au début de chaque zone du tracé suivi ou de la variante choisie ; rien au combiné.
En guidage, anneau orange autour du compteur de vitesse (qui se vide jusqu'à la fin de la zone), limite dans un panneau cerclé d'orange, distance à côté, et annonce une fois à l'approche. « Affichage » : **Zones de
vigilance** (Affichées / Masquées), sinon le réglage du téléphone. Logique dans `coeur/Vigilance.kt`, testée par
`VigilanceTest`.

## Batterie du téléphone

- Position : une par seconde en guidage, toutes les 5 s sinon.
- Guidage laissé sans « Fin » (`coeur/Veille.kt`, testé par `VeilleTest`) : terminé 2 min après l'arrivée finale ; suspendu
  5 min après le débranchement (GPS et service coupés, trajet gardé en mémoire). La voiture rebranchée dans les 4 h, il
  reprend là où elle est, si Android n'a pas fermé l'application entre-temps.
- Notification du guidage : bouton « Arrêter ».
- Autre appli à l'écran de la voiture : la carte cachée ne s'anime plus (`EcranCarte.pause`, `LW.pause`) ; guidage et voix
  continuent.

## Installer

1. **Compiler** : pousser ce dossier sur GitHub ; l'action *Android* produit `LaWatture-essai-apk`.
   En local : Android Studio, dossier `android/`, ou `./gradlew assembleDebug`.
2. **Essayer sans voiture** : installer l'APK, activer le mode développeur d'Android Auto et « Sources inconnues »,
   puis lancer le Desktop Head Unit avec un combiné :

   ```ini
   [general]
   instrumentcluster = true

   [display:cluster]
   displaytype = cluster
   ```

   `./desktop-head-unit -c config/default.ini -c combine.ini`
3. **Dans la voiture** : Android Auto refuse les applis de navigation installées hors du Play Store, même avec
   « Sources inconnues ». Il faut un compte Google Play Console et une piste de **test interne**.
   Dans la Console : *Tester et publier → Paramètres avancés → Facteurs de forme*, ajouter **Android Auto**.
   Pour obtenir le `.aab` signé, créer une clé puis ajouter quatre secrets au dépôt :
   `LW_KEYSTORE_BASE64`, `LW_KEYSTORE_PASSWORD`, `LW_KEY_ALIAS`, `LW_KEY_PASSWORD`.

   ```sh
   keytool -genkeypair -v -keystore envoi.jks -alias lawatture -keyalg RSA -keysize 2048 -validity 10000
   base64 -w0 envoi.jks      # valeur de LW_KEYSTORE_BASE64
   ```

   Ne jamais déposer `envoi.jks` dans le dépôt.

## Organisation

| Fichier | Rôle |
|---|---|
| `coeur/Trace.kt`, `Guidage.kt` | portage de `js/guidage.js` : projection, consignes, annonces |
| `coeur/Energie.kt`, `Bornes.kt`, `Api.kt`, `Reglages.kt` | batterie, bornes, serveurs, réglages `ve:*` |
| `Partage.kt` | menu « Partager » du téléphone pour le site (`window.LWPartage`) : liens, textes, fichiers GPX |
| `Moteur.kt` | guidage en cours, partagé par les deux écrans |
| `coeur/Veille.kt` | fin ou suspension d'un guidage laissé sans « Fin » |
| `Trajet.kt` | manœuvres envoyées à l'ordinateur de bord |
| `voiture/Sessions.kt`, `Ecrans.kt` | écrans central et combiné |
| `voiture/EcranCarte.kt`, `assets/auto/carte.*` | carte dessinée avec les styles et MapLibre du site |
| `coeur/Trafic.kt` | info trafic : lecture, événements sur le tracé, pastille et annonce |

Le guidage est en Kotlin et non dans une page web, car il doit continuer (voix, combiné) quand la carte n'est plus
affichée. Pour éviter que les deux moteurs divergent, `outils/parite.mjs` enregistre les réponses de `js/guidage.js`
et `PariteTest` exige les mêmes du moteur Kotlin, à chaque compilation.

## Différences avec le site

- Trajet enregistré : le tracé figé sur le téléphone (« Tracé enregistré ») est suivi tel quel, rejoint depuis la position
  si on en est loin (`coeur/Fige.kt`). En mode VE avec des recharges enregistrées, le trajet est recalculé (la voiture fait
  de chaque recharge une étape, que le tracé enregistré ne contient pas).
  Chaque recharge enregistrée porte sa place dans le trajet (rang de l'étape suivante et distance depuis le départ) :
  la voiture la remet au même endroit. Les trajets enregistrés avant n'ont pas cette place : la recharge est alors mise
  là où elle allonge le moins le chemin en ligne droite, ce qui peut tomber sur le mauvais tronçon d'un aller-retour.

- Une borne ajoutée pendant le guidage devient une étape du trajet, recalculé en entier ; pas de détour en pointillé.
- Prix des péages : montant total de chaque variante avant le départ (`coeur/Peages.kt`, comme `js/peages.js`) ; pas de détail par gare.
- Pas d'ajout automatique des recharges ni de calibrage de la consommation : à préparer sur le téléphone.
- Un guidage interrompu par l'arrêt de l'application n'est pas repris.
