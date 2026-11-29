/* ============================================================================
   carte.js — couche carte commune à GeoRouter et Roadbook VE (MapLibre GL JS)

   - Fond vectoriel OpenFreeMap (sans clé), styles LaWatture jour / nuit
     (styles/lawatture-jour.json et -nuit.json), bascule automatique selon
     prefers-color-scheme, comme le reste de l'interface.
   - Petite API de type Leaflet (LW.map, LW.marker, LW.polyline, LW.popup…) pour
     que le code métier des deux pages reste en [lat, lng] et en niveaux de zoom
     « Leaflet » (tuiles 256 px). MapLibre travaille en [lng, lat] et en tuiles
     512 px : la conversion (zoom − 1) est faite ici, une seule fois.
   - Les couches de l'app (tracé, péages, bornes…) sont des sources GeoJSON
     MapLibre ; elles sont réinstallées automatiquement après un changement de
     style (jour/nuit), qui efface toutes les couches.
   - Fond optionnel « OpenStreetMap » : style Liberty d'OpenFreeMap (mêmes tuiles
     que le fond LaWatture, donc même cache et même hors-ligne), avec les points
     d'intérêt. Choix manuel, mémorisé (LW_FOND_KEY), commun aux deux pages.
     Un appui sur un point d'intérêt émet « poiclick » (et pas « click »).
   ========================================================================== */
(function (global) {
  'use strict';

  const LZ = 1; // zoom « Leaflet » = zoom MapLibre + 1
  const STYLES = { jour: 'styles/lawatture-jour.json', nuit: 'styles/lawatture-nuit.json', osm: 'https://tiles.openfreemap.org/styles/liberty' };
  const FOND_KEY = 'lw_fond';   // 'lawatture' (défaut) | 'osm'
  function getFond() { try { return localStorage.getItem(FOND_KEY) === 'osm' ? 'osm' : 'lawatture'; } catch (e) { return 'lawatture'; } }

  /* Types de points d'intérêt (schéma OpenMapTiles : class / subclass) en français */
  const POI_FR = {
    supermarket: 'Supermarché', convenience: 'Épicerie', grocery: 'Alimentation', bakery: 'Boulangerie', butcher: 'Boucherie',
    restaurant: 'Restaurant', fast_food: 'Restauration rapide', cafe: 'Café', bar: 'Bar', pub: 'Bar', ice_cream: 'Glacier',
    fuel: 'Station-service', charging_station: 'Borne de recharge', parking: 'Parking', toilets: 'Toilettes', drinking_water: 'Eau potable',
    pharmacy: 'Pharmacie', hospital: 'Hôpital', doctors: 'Médecin', clinic: 'Clinique', dentist: 'Dentiste',
    hotel: 'Hôtel', motel: 'Motel', guest_house: "Chambre d'hôtes", camp_site: 'Camping', caravan_site: 'Aire de camping-car',
    picnic_site: 'Aire de pique-nique', viewpoint: 'Point de vue', attraction: 'Attraction', museum: 'Musée', information: 'Information',
    bank: 'Banque', atm: 'Distributeur', post: 'Poste', post_office: 'Poste', police: 'Police', town_hall: 'Mairie',
    shop: 'Commerce', clothes: 'Vêtements', hardware: 'Bricolage', doityourself: 'Bricolage', car_repair: 'Garage', car: 'Garage',
    laundry: 'Laverie', library: 'Bibliothèque', school: 'École', college: 'Lycée', place_of_worship: 'Lieu de culte',
    playground: 'Aire de jeux', park: 'Parc', sports: 'Sport', swimming_pool: 'Piscine', cinema: 'Cinéma', theatre: 'Théâtre',
    railway: 'Gare', bus: 'Arrêt de bus', airport: 'Aéroport', ferry_terminal: 'Bac / ferry', rest_area: "Aire d'autoroute", services: "Aire de services",
  };
  const poiType = (cls, sub) => POI_FR[sub] || POI_FR[cls] || (sub || cls || '').replace(/_/g, ' ');
  const darkMQ = global.matchMedia ? global.matchMedia('(prefers-color-scheme: dark)') : { matches: false, addEventListener() {} };
  const POS = { topleft: 'top-left', topright: 'top-right', bottomleft: 'bottom-left', bottomright: 'bottom-right' };
  let uid = 0;

  /* ----------------------------- Coordonnées ----------------------------- */
  function latLng(a, b) {
    if (b !== undefined) return { lat: +a, lng: +b };
    if (Array.isArray(a)) return { lat: +a[0], lng: +a[1] };
    if (a && a.lat !== undefined) return { lat: +a.lat, lng: +(a.lng !== undefined ? a.lng : a.lon) };
    return null;
  }
  const toLngLat = (x) => { const p = latLng(x); return [p.lng, p.lat]; };

  class Bounds {
    constructor(a, b) { this._s = Infinity; this._w = Infinity; this._n = -Infinity; this._e = -Infinity; if (a) this.extend(a); if (b) this.extend(b); }
    extend(x) {
      if (!x) return this;
      if (x instanceof Bounds) { if (x.isValid()) { this.extend([x._s, x._w]); this.extend([x._n, x._e]); } return this; }
      if (Array.isArray(x) && x.length && (Array.isArray(x[0]) || (x[0] && typeof x[0] === 'object'))) { x.forEach((p) => this.extend(p)); return this; }
      const p = latLng(x); if (!p || isNaN(p.lat) || isNaN(p.lng)) return this;
      this._s = Math.min(this._s, p.lat); this._n = Math.max(this._n, p.lat);
      this._w = Math.min(this._w, p.lng); this._e = Math.max(this._e, p.lng);
      return this;
    }
    isValid() { return isFinite(this._s) && isFinite(this._w); }
    pad(r) {
      const dy = (this._n - this._s) * r, dx = (this._e - this._w) * r;
      return new Bounds([this._s - dy, this._w - dx], [this._n + dy, this._e + dx]);
    }
    contains(x) { const p = latLng(x); return p.lat >= this._s && p.lat <= this._n && p.lng >= this._w && p.lng <= this._e; }
    getCenter() { return { lat: (this._s + this._n) / 2, lng: (this._w + this._e) / 2 }; }
    getSouthWest() { return { lat: this._s, lng: this._w }; }
    getNorthEast() { return { lat: this._n, lng: this._e }; }
    toML() { return [[this._w, this._s], [this._e, this._n]]; }
  }
  const latLngBounds = (a, b) => new Bounds(a, b);

  function distance(a, b) { // mètres (haversine)
    const p = latLng(a), q = latLng(b), r = Math.PI / 180;
    const dLat = (q.lat - p.lat) * r, dLng = (q.lng - p.lng) * r;
    const h = Math.sin(dLat / 2) ** 2 + Math.cos(p.lat * r) * Math.cos(q.lat * r) * Math.sin(dLng / 2) ** 2;
    return 2 * 6371008.8 * Math.asin(Math.min(1, Math.sqrt(h)));
  }

  // Géométrie écran (remplace L.LineUtil)
  function closestPointOnSegment(p, a, b) {
    const dx = b.x - a.x, dy = b.y - a.y, l2 = dx * dx + dy * dy;
    const t = l2 > 0 ? Math.max(0, Math.min(1, ((p.x - a.x) * dx + (p.y - a.y) * dy) / l2)) : 0;
    return { x: a.x + t * dx, y: a.y + t * dy };
  }
  function pointToSegmentDistance(p, a, b) { const c = closestPointOnSegment(p, a, b); return Math.hypot(p.x - c.x, p.y - c.y); }

  function el(tag, className, parent) {
    const e = document.createElement(tag);
    if (className) e.className = className;
    if (parent) parent.appendChild(e);
    return e;
  }
  function stopEvents(e) {
    ['click', 'dblclick', 'mousedown', 'touchstart', 'pointerdown', 'wheel', 'contextmenu'].forEach((t) =>
      e.addEventListener(t, (ev) => ev.stopPropagation(), { passive: true }));
  }

  /* ------------------------------- Styles -------------------------------- */
  const styleCache = {};
  async function loadStyle(mode) {
    if (!styleCache[mode]) {
      const url = new URL(STYLES[mode], global.location.href).href;
      styleCache[mode] = fetch(url).then((r) => r.json()).then((st) => {
        // chemins relatifs (sprite hébergé dans le dépôt) -> absolus
        if (Array.isArray(st.sprite)) st.sprite.forEach((s) => { s.url = new URL(s.url, global.location.href).href; });
        else if (typeof st.sprite === 'string') st.sprite = new URL(st.sprite, global.location.href).href;
        return st;
      });
    }
    return JSON.parse(JSON.stringify(await styleCache[mode]));
  }
  // Fond OpenStreetMap choisi : Liberty (pas de version sombre) ; sinon LaWatture jour / nuit selon le thème
  const themeMode = () => (getFond() === 'osm' ? 'osm' : (darkMQ.matches ? 'nuit' : 'jour'));

  /* -------------------------------- Carte -------------------------------- */
  class LWMap {
    constructor(container, opts = {}) {
      this._overlays = new Map();   // id -> overlay (polyline, geojson…), réinstallés après setStyle
      this._handlers = {};
      this._popup = null;
      this.mode = themeMode();
      const bg = this.mode === 'nuit' ? '#0e0e11' : '#f2f2ee';
      this.gl = new global.maplibregl.Map({
        container,
        style: { version: 8, sources: {}, layers: [{ id: 'lw-bg', type: 'background', paint: { 'background-color': bg } }] },
        center: [1.888, 46.603], zoom: 4.5,
        minZoom: (opts.minZoom != null ? opts.minZoom : 2) - LZ,
        maxZoom: (opts.maxZoom != null ? opts.maxZoom : 19) - LZ,
        attributionControl: { compact: true },
        dragRotate: !!opts.rotate, pitchWithRotate: false, touchPitch: false, maxPitch: opts.pitch ? 70 : 0,
        fadeDuration: 150,
      });
      if (!opts.rotate) this.gl.touchZoomRotate.disableRotation();
      this.gl.keyboard.disableRotation && !opts.rotate && this.gl.keyboard.disableRotation();
      this.gl.on('style.load', () => this._installAll());
      // Erreurs de carte (tuile non chargée hors réseau…) : remontées au plus une fois toutes les 15 s
      let lastErr = 0;
      this.gl.on('error', (e) => {
        if (!opts.onError || Date.now() - lastErr < 15000) return;
        lastErr = Date.now();
        opts.onError(e && e.error ? e.error.message || String(e.error) : 'erreur carte');
      });
      // Points d'intérêt (fond OpenStreetMap) : appui -> « poiclick » ; curseur main au survol
      this.gl.on('click', (e) => {
        const tg = e.originalEvent && e.originalEvent.target;
        if (tg && tg.closest && tg.closest('.maplibregl-marker, .maplibregl-popup, .maplibregl-ctrl')) return;
        if (this._hitsInteractive(e.point)) return;   // une surcouche de l'app (bornes, tracé…) passe avant
        const f = this._poiAt(e.point);
        if (!f) return;
        const p = f.properties || {}, c = f.geometry && f.geometry.coordinates;
        const ll = (f.geometry && f.geometry.type === 'Point' && c) ? { lat: c[1], lng: c[0] } : { lat: e.lngLat.lat, lng: e.lngLat.lng };
        this._emit('poiclick', { latlng: ll, name: p['name:fr'] || p.name || p['name:latin'] || '', type: poiType(p.class, p.subclass), cls: p.class, subclass: p.subclass, properties: p });
      });
      this.gl.on('mousemove', (e) => { if (this.mode === 'osm') this.gl.getCanvas().style.cursor = this._poiAt(e.point) ? 'pointer' : ''; });
      if (opts.zoomControl !== false) this.gl.addControl(new global.maplibregl.NavigationControl({ showCompass: !!opts.rotate && opts.compass !== false, visualizePitch: false }), 'top-left');
      this.setTheme(this.mode);
      darkMQ.addEventListener('change', () => this.setTheme(themeMode()));
    }

    /* --- fond : 'lawatture' (jour / nuit automatique) ou 'osm' (points d'intérêt) --- */
    getFond() { return getFond(); }
    setFond(f) {
      try { localStorage.setItem(FOND_KEY, f === 'osm' ? 'osm' : 'lawatture'); } catch (e) {}
      this.closePopup();
      this.setTheme(themeMode());
      this._emit('fondchange', { fond: getFond() });
      return this;
    }
    _poiAt(point) {
      if (this.mode !== 'osm') return null;
      const layers = ((this.gl.getStyle() || {}).layers || []).filter((l) => l['source-layer'] === 'poi' && l.type === 'symbol').map((l) => l.id);
      if (!layers.length) return null;
      const r = 12, feats = this.gl.queryRenderedFeatures([[point.x - r, point.y - r], [point.x + r, point.y + r]], { layers });
      return feats.find((f) => f.properties && (f.properties.name || f.properties['name:fr'])) || feats[0] || null;
    }

    /* --- style jour/nuit --- */
    async setTheme(mode) {
      this.mode = mode;
      try {
        const st = await loadStyle(mode);
        if (this.mode !== mode) return;
        this.gl.setStyle(st, { diff: false });
        this._emit('themechange', { mode });
      } catch (e) { this._emit('error', { message: 'Style ' + mode + ' : ' + e.message }); }
    }
    // Couche d'insertion des surcouches « sous les étiquettes » : première étiquette située APRÈS la
    // dernière couche de routes (dans Positron, le nom des plans d'eau est dessiné avant les routes :
    // s'insérer sous lui placerait le tracé sous toutes les routes).
    firstSymbolLayer() {
      const layers = (this.gl.getStyle() || {}).layers || [];
      let lastRoad = -1;
      layers.forEach((x, i) => { if (x['source-layer'] === 'transportation' && x.type !== 'symbol') lastRoad = i; });
      const l = layers.find((x, i) => i > lastRoad && x.type === 'symbol');
      return l ? l.id : undefined;
    }
    _installAll() { this._overlays.forEach((o) => { try { o._install(); } catch (e) { console.warn('overlay', o._id, e); } }); this._emit('styleready', {}); }
    _register(o) { this._overlays.set(o._id, o); if (this.gl.isStyleLoaded() || this.gl.getStyle()) { try { o._install(); } catch (e) { /* style pas prêt : installé au style.load */ } } }
    _unregister(o) { this._overlays.delete(o._id); }

    /* --- vue --- */
    getZoom() { return this.gl.getZoom() + LZ; }
    setZoom(z, o = {}) { (o.animate === false ? this.gl.jumpTo.bind(this.gl) : this.gl.easeTo.bind(this.gl))({ zoom: z - LZ, duration: 250 }); return this; }
    getCenter() { const c = this.gl.getCenter(); return { lat: c.lat, lng: c.lng }; }
    getBounds() { const b = this.gl.getBounds(); return new Bounds([b.getSouth(), b.getWest()], [b.getNorth(), b.getEast()]); }
    getSize() { const c = this.gl.getContainer(); return { x: c.clientWidth, y: c.clientHeight }; }
    getContainer() { return this.gl.getContainer(); }
    setView(x, z, o = {}) {
      const opts = { center: toLngLat(x) };
      if (z != null) opts.zoom = z - LZ;
      if (o.bearing != null) opts.bearing = o.bearing;
      if (o.pitch != null) opts.pitch = o.pitch;
      if (o.animate) this.gl.easeTo({ ...opts, duration: o.duration || 400 }); else this.gl.jumpTo(opts);
      return this;
    }
    panTo(x, o = {}) { return this.setView(x, null, { ...o, animate: o.animate !== false }); }
    fitBounds(b, o = {}) {
      const bounds = b instanceof Bounds ? b : new Bounds(b);
      if (!bounds.isValid()) return this;
      let padding;
      if (o.paddingTopLeft || o.paddingBottomRight) {
        const tl = o.paddingTopLeft || [0, 0], br = o.paddingBottomRight || [0, 0];
        padding = { left: tl[0], top: tl[1], right: br[0], bottom: br[1] };
      } else {
        const p = o.padding || [0, 0]; padding = { left: p[0], right: p[0], top: p[1], bottom: p[1] };
      }
      const size = this.getSize();
      // MapLibre refuse un padding plus grand que la carte (carte réduite par le panneau)
      if (padding.left + padding.right >= size.x - 10 || padding.top + padding.bottom >= size.y - 10) padding = 5;
      const opts = { padding, duration: o.animate ? 400 : 0 };
      if (o.maxZoom != null) opts.maxZoom = o.maxZoom - LZ;
      if (o.bearing != null) opts.bearing = o.bearing;
      if (o.pitch != null && Math.abs(this.gl.getPitch() - o.pitch) > 0.1) this.gl.jumpTo({ pitch: o.pitch });
      try { this.gl.fitBounds(bounds.toML(), opts); } catch (e) { /* conteneur de taille nulle */ }
      return this;
    }
    invalidateSize() { this.gl.resize(); return this; }
    isZooming() { return this.gl.isZooming(); }
    setBearing(b) { this.gl.setBearing(b); return this; }
    getBearing() { return this.gl.getBearing(); }
    getPitch() { return this.gl.getPitch(); }

    /* --- projections écran --- */
    latLngToLayerPoint(x) { const p = this.gl.project(toLngLat(x)); return { x: p.x, y: p.y }; }
    layerPointToLatLng(p) { const c = this.gl.unproject([p.x, p.y]); return { lat: c.lat, lng: c.lng }; }
    distance(a, b) { return distance(a, b); }

    /* --- couches et contrôles --- */
    hasLayer(o) { return !!o && o._map === this; }
    addLayer(o) { o.addTo(this); return this; }
    removeLayer(o) { if (o && o._map === this) o.remove(); return this; }
    addControl(c) { c.addTo(this); return this; }
    removeControl(c) { c.remove(); return this; }

    /* --- popups --- */
    closePopup() { if (this._popup) this._popup.remove(); return this; }
    _setPopup(p) { if (this._popup && this._popup !== p) this._popup.remove(); this._popup = p; }

    /* --- événements (latlng fourni pour click) --- */
    on(types, fn) {
      types.split(/\s+/).forEach((t) => {
        if (!t) return;
        if (['popupclose', 'themechange', 'styleready', 'error', 'overlayadd', 'overlayremove', 'poiclick', 'fondchange'].includes(t)) { (this._handlers[t] = this._handlers[t] || []).push(fn); return; }
        let w = fn;
        if (t === 'click' || t === 'contextmenu' || t === 'dblclick') {
          w = (e) => {
            const tg = e.originalEvent && e.originalEvent.target;
            if (tg && tg.closest && tg.closest('.maplibregl-marker, .maplibregl-popup, .maplibregl-ctrl')) return;
            if (t === 'click' && this._hitsInteractive(e.point)) return;
            if (t === 'click' && this._poiAt(e.point)) return;   // appui sur un point d'intérêt : géré par « poiclick »
            fn({ latlng: { lat: e.lngLat.lat, lng: e.lngLat.lng }, originalEvent: e.originalEvent, point: e.point });
          };
        }
        fn['_lw_' + t] = w;
        this.gl.on(t, w);
      });
      return this;
    }
    off(types, fn) {
      types.split(/\s+/).forEach((t) => {
        if (this._handlers[t]) { this._handlers[t] = this._handlers[t].filter((f) => f !== fn); return; }
        const w = fn && fn['_lw_' + t]; if (w) this.gl.off(t, w);
      });
      return this;
    }
    _hitsInteractive(point) {
      const ids = [];
      this._overlays.forEach((o) => { if (o._clicks && o._clicks.length) o._layerIds().forEach((id) => { if (this.gl.getLayer(id)) ids.push(id); }); });
      return ids.length > 0 && this.gl.queryRenderedFeatures(point, { layers: ids }).length > 0;
    }
    _emit(t, e) { (this._handlers[t] || []).forEach((f) => { try { f(e); } catch (err) { console.error(err); } }); }

    /* --- préchargement : URL d'une tuile vectorielle (z ≤ 14) --- */
    tileUrl(z, x, y) {
      const src = this.gl.getSource('openmaptiles');
      const tpl = src && src.tiles && src.tiles[0];
      return tpl ? tpl.replace('{z}', z).replace('{x}', x).replace('{y}', y) : null;
    }
    tileMaxZoom() { const src = this.gl.getSource('openmaptiles'); return (src && src.maxzoom) || 14; }
  }

  /* ------------------------------ Contrôles ------------------------------ */
  // LW.control(position, onAdd(map) -> HTMLElement). L'élément reçoit le style de groupe MapLibre.
  class Control {
    constructor(position, onAdd) { this._pos = POS[position] || position || 'top-left'; this._onAdd = onAdd; }
    addTo(map) {
      this._map = map;
      const self = this;
      this._ctl = {
        onAdd() { const c = self._onAdd(map); c.classList.add('maplibregl-ctrl'); self._el = c; stopEvents(c); return c; },
        onRemove() { if (self._el && self._el.parentNode) self._el.parentNode.removeChild(self._el); self._el = null; self._map = null; },
      };
      map.gl.addControl(this._ctl, this._pos);
      return this;
    }
    remove() { if (this._map && this._ctl) this._map.gl.removeControl(this._ctl); this._map = null; this._el = null; return this; }
    getContainer() { return this._el || null; }
  }
  /* Transparence des tracés : un bouton de la taille des autres ; un appui ouvre, à côté, 4 niveaux
     (100 / 70 / 40 / 15 %) et un curseur fin. Fermeture 3 s après le dernier réglage ou au toucher de
     la carte. Valeur non mémorisée : 100 % à chaque ouverture de la page. onChange(valeur 0-1). */
  function opacityControl(map, position, onChange, initial) {
    let value = initial != null ? initial : 1, pop = null, timer = null, btn = null, lbl = null;
    const LEVELS = [1, 0.7, 0.4, 0.15];
    const close = () => { clearTimeout(timer); if (pop) { pop.remove(); pop = null; } if (btn) btn.classList.remove('active-mode'); };
    const arm = () => { clearTimeout(timer); timer = setTimeout(close, 3000); };
    const set = (v) => {
      value = Math.max(0.05, Math.min(1, v));
      if (lbl) lbl.textContent = Math.round(value * 100);
      if (pop) { pop.querySelectorAll('.lw-op-lvl').forEach((b) => b.classList.toggle('on', Math.abs(+b.dataset.v - value) < 0.01)); const r = pop.querySelector('input'); if (r && document.activeElement !== r) r.value = value; }
      onChange(value);
    };
    const open = () => {
      if (pop) { close(); return; }
      const box = map.getContainer(), cr = box.getBoundingClientRect(), br = btn.getBoundingClientRect();
      pop = el('div', 'lw-op-pop', box);
      stopEvents(pop);
      const row = el('div', 'lw-op-row', pop);
      LEVELS.forEach((v) => { const b = el('button', 'lw-op-lvl', row); b.type = 'button'; b.dataset.v = v; b.textContent = Math.round(v * 100) + ' %'; b.onclick = (e) => { e.stopPropagation(); set(v); arm(); }; });
      const r = el('input', '', pop); r.type = 'range'; r.min = '0.05'; r.max = '1'; r.step = '0.05'; r.value = value; r.setAttribute('aria-label', 'Transparence des tracés');
      r.oninput = () => { set(parseFloat(r.value)); arm(); };
      // à droite du bouton s'il est à gauche de la carte, sinon à sa gauche
      const left = br.left - cr.left < cr.width / 2;
      pop.style.top = Math.max(4, br.top - cr.top) + 'px';
      if (left) pop.style.left = (br.right - cr.left + 8) + 'px'; else pop.style.right = (cr.right - br.left + 8) + 'px';
      btn.classList.add('active-mode');
      set(value); arm();
    };
    map.on('dragstart', close);   // geste de l'utilisateur (pas les recentrages automatiques du guidage)
    map.on('click', close);
    const ctl = new Control(position, () => {
      const g = el('div', 'maplibregl-ctrl-group');
      btn = el('a', 'lw-op-btn brouter-ctrl-btn', g);
      btn.title = 'Transparence des tracés'; btn.setAttribute('aria-label', btn.title);
      btn.innerHTML = '<svg viewBox="0 0 24 24" style="width:16px;height:16px"><circle cx="12" cy="12" r="8.5" fill="none" stroke="currentColor" stroke-width="2"/><path d="M12 3.5a8.5 8.5 0 0 1 0 17z" fill="currentColor"/></svg>';
      lbl = el('span', 'lw-op-val', btn); lbl.textContent = Math.round(value * 100);
      btn.onclick = (e) => { e.preventDefault(); e.stopPropagation(); open(); };
      return g;
    });
    ctl.addTo(map);
    ctl.setValue = set; ctl.getValue = () => value; ctl.close = close;
    return ctl;
  }

  function scaleControl(map, position) { map.gl.addControl(new global.maplibregl.ScaleControl({ unit: 'metric', maxWidth: 100 }), POS[position] || 'bottom-left'); }

  /* ------------------------------- Popups -------------------------------- */
  class Popup {
    constructor(opts = {}) {
      this._opts = opts;
      this._p = new global.maplibregl.Popup({
        closeButton: opts.closeButton !== false, closeOnClick: opts.closeOnClick !== false,
        maxWidth: (opts.maxWidth || 300) + 'px', className: opts.className || '', offset: opts.offset || 0,
        focusAfterOpen: false,
      });
      this._p.on('close', () => { const m = this._map; this._map = null; if (m) { if (m._popup === this) m._popup = null; m._emit('popupclose', { popup: this }); } if (this._onClose) this._onClose(); });
    }
    setLatLng(x) { this._ll = latLng(x); this._p.setLngLat(toLngLat(x)); return this; }
    setContent(c) {
      if (typeof c === 'string') this._p.setHTML(c); else this._p.setDOMContent(c);
      const ce = this.getElement() && this.getElement().querySelector('.maplibregl-popup-content');
      if (ce && this._opts.minWidth) ce.style.minWidth = this._opts.minWidth + 'px';
      return this;
    }
    openOn(map) {
      map._setPopup(this); this._map = map; this._p.addTo(map.gl);
      const ce = this.getElement() && this.getElement().querySelector('.maplibregl-popup-content');
      if (ce && this._opts.minWidth) ce.style.minWidth = this._opts.minWidth + 'px';
      return this;
    }
    getElement() { return this._p.getElement(); }
    isOpen() { return !!this._map; }
    remove() { this._p.remove(); return this; }
  }

  /* ------------------------------ Marqueurs ------------------------------ */
  // opts : { html, className, anchor: 'center'|'bottom', offset:[x,y], draggable, zIndex, interactive }
  class Marker {
    constructor(x, opts = {}) {
      this._ll = latLng(x);
      this._opts = opts;
      this._el = el('div', 'lw-marker');
      this._cls = (opts.className || '').split(/\s+/).filter(Boolean);
      this._cls.forEach((c) => this._el.classList.add(c));
      this._el.innerHTML = opts.html || '';
      if (opts.zIndex) this._el.style.zIndex = opts.zIndex;
      if (opts.interactive === false) this._el.style.pointerEvents = 'none';
      this._m = new global.maplibregl.Marker({
        element: this._el, anchor: opts.anchor || 'center', offset: opts.offset || [0, 0],
        draggable: !!opts.draggable, rotationAlignment: 'viewport', pitchAlignment: 'viewport',
      }).setLngLat(toLngLat(x));
      this._handlers = {};
      this._dragged = false;
      this._m.on('dragstart', () => { this._dragged = true; this._fire('dragstart', {}); });
      this._m.on('drag', () => { this._ll = this._fromML(); this._fire('drag', {}); });
      this._m.on('dragend', () => { this._ll = this._fromML(); this._fire('dragend', {}); setTimeout(() => { this._dragged = false; }, 50); });
      this._el.addEventListener('click', (ev) => {
        ev.stopPropagation();
        if (this._dragged) return;
        this._fire('click', { originalEvent: ev });
        if (this._popupContent !== undefined) { if (this.isPopupOpen()) this.closePopup(); else this.openPopup(); }
      });
    }
    _fromML() { const c = this._m.getLngLat(); return { lat: c.lat, lng: c.lng }; }
    _fire(t, e) { e.target = this; (this._handlers[t] || []).forEach((f) => f(e)); }
    on(t, fn) { t.split(/\s+/).forEach((x) => { (this._handlers[x] = this._handlers[x] || []).push(fn); }); return this; }
    addTo(map) { if (this._map === map) return this; this._map = map; this._m.addTo(map.gl); return this; }
    remove() { this.closePopup(); this._m.remove(); this._map = null; return this; }
    getLatLng() { return { ...this._ll }; }
    setLatLng(x) { this._ll = latLng(x); this._m.setLngLat(toLngLat(x)); if (this._popup && this._popup.isOpen()) this._popup.setLatLng(x); return this; }
    getElement() { return this._el; }
    setIcon(opts) {
      if (opts.html !== undefined) this._el.innerHTML = opts.html;
      if (opts.className !== undefined) {
        this._cls.forEach((c) => this._el.classList.remove(c));
        this._cls = opts.className.split(/\s+/).filter(Boolean);
        this._cls.forEach((c) => this._el.classList.add(c));
      }
      if (opts.offset) this._m.setOffset(opts.offset);
      return this;
    }
    setZIndexOffset(z) { this._el.style.zIndex = z || ''; return this; }
    setDraggable(v) { this._m.setDraggable(!!v); return this; }
    bindPopup(content, opts = {}) { this._popupContent = content; this._popupOpts = opts; return this; }
    _resolve() { const c = this._popupContent; return typeof c === 'function' ? c(this) : c; }
    openPopup() {
      if (!this._map || this._popupContent === undefined) return this;
      const o = this._popupOpts || {};
      if (!this._popup) { this._popup = new Popup({ ...o, offset: o.offset != null ? o.offset : 10 }); }
      this._popup.setLatLng(this._ll).setContent(this._resolve()).openOn(this._map);
      return this;
    }
    closePopup() { if (this._popup && this._popup.isOpen()) this._popup.remove(); return this; }
    isPopupOpen() { return !!(this._popup && this._popup.isOpen()); }
    getPopup() { return this._popup || null; }
  }

  /* ------------------------ Couches GeoJSON (overlays) ------------------- */
  // Base : une source GeoJSON + une ou plusieurs couches MapLibre, réinstallées après chaque changement de style.
  class GeoJSONOverlay {
    constructor(opts = {}) {
      this._id = opts.id || ('lw-' + (++uid));
      this._data = opts.data || { type: 'FeatureCollection', features: [] };
      this._layers = opts.layers || [];        // [{ suffix, type, paint, layout, filter, minzoom }]
      this._before = opts.before;              // 'labels' (défaut : sous les étiquettes), 'top', ou id de couche
      this._sourceOpts = opts.sourceOpts || {};
      this._z = opts.z || 0;
      this._images = opts.images || {};       // { nom: () => ImageData } : icônes ajoutées au style (réajoutées après bascule jour/nuit)
      this._clicks = [];
    }
    _layerIds() { return this._layers.map((l, i) => this._id + (l.suffix || ('-' + i))); }
    _band() { return this._before === 'top' ? 'top' : 'labels'; }
    _beforeId() {
      // juste sous la première couche d'un overlay de z supérieur, dans la même bande
      const higher = new Set();
      this._map._overlays.forEach((o) => { if (o !== this && o._band && o._band() === this._band() && (o._z || 0) > this._z) o._layerIds().forEach((id) => higher.add(id)); });
      if (higher.size) { const hit = (this._map.gl.getStyle().layers || []).find((l) => higher.has(l.id)); if (hit) return hit.id; }
      if (this._before === 'top') return undefined;
      if (this._before && this._before !== 'labels') return this._map.gl.getLayer(this._before) ? this._before : undefined;
      return this._map.firstSymbolLayer();
    }
    _install() {
      const gl = this._map && this._map.gl; if (!gl || !gl.getStyle()) return;
      Object.entries(this._images).forEach(([name, make]) => {
        if (!gl.hasImage(name)) { const img = make(); gl.addImage(name, img, { pixelRatio: img.pixelRatio || 1 }); }
      });
      if (!gl.getSource(this._id)) gl.addSource(this._id, { type: 'geojson', data: this._data, ...this._sourceOpts });
      const before = this._beforeId();
      this._layers.forEach((l, i) => {
        const id = this._layerIds()[i];
        if (gl.getLayer(id)) return;
        const spec = { id, type: l.type, source: this._id, paint: l.paint || {}, layout: l.layout || {} };
        if (l.filter) spec.filter = l.filter;
        if (l.minzoom != null) spec.minzoom = l.minzoom;
        if (l.maxzoom != null) spec.maxzoom = l.maxzoom;
        gl.addLayer(spec, before);
      });
    }
    addTo(map) {
      if (this._map === map) return this;
      this._map = map; map._register(this);
      this._clicks.forEach((c) => this._bindClick(c));
      return this;
    }
    remove() {
      const map = this._map; if (!map) return this;
      const gl = map.gl;
      this._clicks.forEach((c) => { this._layerIds().forEach((id) => { gl.off('click', id, c.w); gl.off('mouseenter', id, c.enter); gl.off('mouseleave', id, c.leave); }); });
      this._layerIds().forEach((id) => { if (gl.getLayer(id)) gl.removeLayer(id); });
      if (gl.getSource(this._id)) gl.removeSource(this._id);
      map._unregister(this); this._map = null;
      return this;
    }
    setData(d) { this._data = d; const s = this._map && this._map.gl.getSource(this._id); if (s) s.setData(d); return this; }
    getData() { return this._data; }
    addData(d) {
      const feats = d.type === 'FeatureCollection' ? d.features : [d];
      const cur = this._data.type === 'FeatureCollection' ? this._data.features : [this._data];
      return this.setData({ type: 'FeatureCollection', features: cur.concat(feats) });
    }
    setPaint(prop, v, suffixIndex) {
      this._layers.forEach((l, i) => { if (suffixIndex != null && i !== suffixIndex) return; if (l.paint && prop in l.paint) l.paint[prop] = v; else if (suffixIndex != null) { l.paint = l.paint || {}; l.paint[prop] = v; } });
      if (!this._map) return this;
      this._layerIds().forEach((id, i) => { if (suffixIndex != null && i !== suffixIndex) return; const L = this._layers[i]; if (this._map.gl.getLayer(id) && L.paint && prop in L.paint) this._map.gl.setPaintProperty(id, prop, v); });
      return this;
    }
    setFilter(filter, suffixIndex) {
      this._layers.forEach((l, i) => { if (suffixIndex == null || i === suffixIndex) l.filter = filter; });
      if (!this._map) return this;
      this._layerIds().forEach((id, i) => { if ((suffixIndex == null || i === suffixIndex) && this._map.gl.getLayer(id)) this._map.gl.setFilter(id, filter); });
      return this;
    }
    bringToFront() { if (!this._map) return this; const b = this._beforeId(); this._layerIds().forEach((id) => { if (this._map.gl.getLayer(id)) this._map.gl.moveLayer(id, b); }); return this; }
    getBounds() {
      const b = new Bounds();
      const walk = (c) => { if (typeof c[0] === 'number') b.extend([c[1], c[0]]); else c.forEach(walk); };
      (this._data.features || []).forEach((f) => f.geometry && walk(f.geometry.coordinates));
      return b;
    }
    // click : fn({ latlng, feature, originalEvent })
    on(t, fn) {
      if (t !== 'click') return this;
      const c = {
        w: (e) => { if (c.last === e.originalEvent) return; c.last = e.originalEvent; fn({ latlng: { lat: e.lngLat.lat, lng: e.lngLat.lng }, feature: e.features && e.features[0], originalEvent: e.originalEvent, point: e.point }); },
        enter: () => { if (this._map) this._map.gl.getCanvas().style.cursor = 'pointer'; },
        leave: () => { if (this._map) this._map.gl.getCanvas().style.cursor = ''; },
      };
      this._clicks.push(c);
      if (this._map) this._bindClick(c);
      return this;
    }
    _bindClick(c) { const gl = this._map.gl; this._layerIds().forEach((id) => { gl.on('click', id, c.w); gl.on('mouseenter', id, c.enter); gl.on('mouseleave', id, c.leave); }); }
  }

  // Polyligne de type Leaflet : latlngs [[lat,lng],…] ; opts { color, weight, opacity, dashArray, interactive, before }
  // + lineMetrics (source avec ['line-progress']) et gradient (expression 'line-gradient', exige lineMetrics)
  class Polyline extends GeoJSONOverlay {
    constructor(latlngs, opts = {}) {
      super({ id: opts.id, before: opts.before, z: opts.z, sourceOpts: opts.lineMetrics ? { lineMetrics: true } : {},
        layers: [{ type: 'line', layout: { 'line-cap': 'round', 'line-join': 'round' },
        paint: { 'line-color': opts.color || '#3388ff', 'line-width': opts.weight != null ? opts.weight : 3, 'line-opacity': opts.opacity != null ? opts.opacity : 1,
          ...(opts.dashArray ? { 'line-dasharray': opts.dashArray } : {}), ...(opts.gradient ? { 'line-gradient': opts.gradient } : {}) } }] });
      this._ll = [];
      this.setLatLngs(latlngs || []);
    }
    setLatLngs(lls) {
      const multi = lls.length > 0 && Array.isArray(lls[0]) && (Array.isArray(lls[0][0]) || (lls[0][0] && typeof lls[0][0] === 'object'));
      if (multi) {
        this._ll = lls.map((seg) => seg.map((p) => latLng(p)));
        const lines = this._ll.map((seg) => seg.map((p) => [p.lng, p.lat])).filter((c) => c.length > 1);
        return this.setData({ type: 'FeatureCollection', features: lines.length ? [{ type: 'Feature', properties: {}, geometry: { type: 'MultiLineString', coordinates: lines } }] : [] });
      }
      this._ll = lls.map((p) => latLng(p));
      const coords = this._ll.map((p) => [p.lng, p.lat]);
      return this.setData({ type: 'FeatureCollection', features: coords.length > 1 ? [{ type: 'Feature', properties: {}, geometry: { type: 'LineString', coordinates: coords } }] : [] });
    }
    getLatLngs() { return this._ll.slice(); }
    getBounds() { return new Bounds(this._ll); }
    setStyle(s) {
      if (s.opacity != null) this.setPaint('line-opacity', s.opacity);
      if (s.color != null) this.setPaint('line-color', s.color);
      if (s.weight != null) this.setPaint('line-width', s.weight);
      return this;
    }
  }

  // Cercle géographique (rayon en mètres), ex. précision GPS
  class Circle extends GeoJSONOverlay {
    constructor(x, opts = {}) {
      super({ id: opts.id, before: opts.before, z: opts.z, layers: [
        { type: 'fill', paint: { 'fill-color': opts.fillColor || opts.color || '#3388ff', 'fill-opacity': opts.fillOpacity != null ? opts.fillOpacity : 0.15 } },
        { type: 'line', paint: { 'line-color': opts.color || '#3388ff', 'line-width': opts.weight != null ? opts.weight : 1, 'line-opacity': opts.opacity != null ? opts.opacity : 0.5 } },
      ] });
      this._c = latLng(x); this._r = opts.radius || 10; this._update();
    }
    _update() {
      const n = 48, r = this._r / 6371008.8, lat = this._c.lat * Math.PI / 180, lng = this._c.lng * Math.PI / 180, ring = [];
      for (let i = 0; i <= n; i++) {
        const b = 2 * Math.PI * i / n;
        const la = Math.asin(Math.sin(lat) * Math.cos(r) + Math.cos(lat) * Math.sin(r) * Math.cos(b));
        const lo = lng + Math.atan2(Math.sin(b) * Math.sin(r) * Math.cos(lat), Math.cos(r) - Math.sin(lat) * Math.sin(la));
        ring.push([lo * 180 / Math.PI, la * 180 / Math.PI]);
      }
      this.setData({ type: 'Feature', properties: {}, geometry: { type: 'Polygon', coordinates: [ring] } });
    }
    setLatLng(x) { this._c = latLng(x); this._update(); return this; }
    setRadius(r) { this._r = r; this._update(); return this; }
  }

  /* -------------------------------- Export ------------------------------- */
  global.LW = {
    LZ, STYLES, poiType,
    map: (container, opts) => new LWMap(container, opts),
    latLng, latLngBounds, distance,
    marker: (x, opts) => new Marker(x, opts),
    popup: (opts) => new Popup(opts),
    polyline: (lls, opts) => new Polyline(lls, opts),
    circle: (x, opts) => new Circle(x, opts),
    geojson: (opts) => new GeoJSONOverlay(opts),
    control: (position, onAdd) => new Control(position, onAdd),
    scaleControl, opacityControl,
    el, stopEvents,
    closestPointOnSegment, pointToSegmentDistance,
    themeMode,
  };
})(window);
