// Hejje replay video: draws the trip over a 3D landscape built from map and terrain data, with its
// real sky and weather, and encodes it with the phone's video encoder. Data comes from the app (Android.data()); the
// finished MP4 goes back in pieces (Android.chunk). Every frame is a function of time alone.
'use strict';
const W = 1080, H = 1920, FPS = 30;
const SANS = 'Roboto, Inter, "Noto Sans", sans-serif';
const stage = document.getElementById('stage');
const out = document.getElementById('out'), og = out.getContext('2d');
const mk = () => { const c = document.createElement('canvas'); c.width = W; c.height = H; return c; };
const skyC = mk(), fxC = mk(), grC = mk();
const sk = skyC.getContext('2d'), fx = fxC.getContext('2d'), gr = grC.getContext('2d');
const probe = document.createElement('canvas'); probe.width = 27; probe.height = 480; const pg = probe.getContext('2d', { willReadFrequently: true });

const clamp = (x, a = 0, b = 1) => Math.min(b, Math.max(a, x));
const lerp = (a, b, t) => a + (b - a) * t;
const ease = t => (t = clamp(t), t < .5 ? 4 * t * t * t : 1 - Math.pow(-2 * t + 2, 3) / 2);
const smooth = t => (t = clamp(t), t * t * (3 - 2 * t));
const hex = h => [parseInt(h.slice(1, 3), 16), parseInt(h.slice(3, 5), 16), parseInt(h.slice(5, 7), 16)];
const mix = (a, b, t) => a.map((v, i) => Math.round(lerp(v, b[i], t)));
const css = (c, a = 1) => `rgba(${c[0]},${c[1]},${c[2]},${a})`;
const toRad = x => x * Math.PI / 180, toDeg = x => x * 180 / Math.PI;
const sleep = ms => new Promise(r => setTimeout(r, ms));
let seed = 5; const rnd = () => (seed = (seed * 16807) % 2147483647) / 2147483647;

function fit() { const s = Math.min(innerWidth / W, innerHeight / H); stage.style.transform = `translate(${(innerWidth - W * s) / 2}px,${(innerHeight - H * s) / 2}px) scale(${s})`; }
addEventListener('resize', fit); fit();

// ---------------- trip ----------------
let D, route, L, map, stars = [], rain = [], CLOUD;
function at(d) {
  let lo = 0, hi = route.length - 1; d = clamp(d, 0, L);
  while (hi - lo > 1) { const m = (lo + hi) >> 1; if (route[m].d <= d) lo = m; else hi = m; }
  const a = route[lo], b = route[hi], f = b.d > a.d ? (d - a.d) / (b.d - a.d) : 0;
  return { lon: lerp(a.lon, b.lon, f), lat: lerp(a.lat, b.lat, f), t: lerp(a.t, b.t, f), sunEl: lerp(a.sunEl, b.sunEl, f), sunAz: lerp(a.sunAz, b.sunAz, f) };
}
function weather(ts) {
  const w = D.weather;
  if (!w || !w.length) return { known: false, cloud: 0, rain: 0, vis: 30000, code: 0 };
  let i = 0; while (i < w.length - 2 && w[i + 1].t + 1800 <= ts) i++;
  const a = w[i], b = w[Math.min(i + 1, w.length - 1)], f = clamp((ts - (a.t + 1800)) / 3600);
  return { known: true, cloud: lerp(a.cloud, b.cloud, f), rain: lerp(a.rain, b.rain, f), vis: lerp(a.vis, b.vis, f), code: f < .5 ? a.code : b.code };
}

// ---------------- timing and height ----------------
// Calm everywhere: at highlights, sunrise or sunset, rain and the ends the road slides past at a
// calm pace at navigation height; between them it eases (over a few seconds) to at most twice that
// pace, and on long trips the camera also climbs gradually so the trip fits in a minute, coming
// back down gradually for the next moment. The arrow never stops moving.
const Z_NAV = 16.6, Z_MIN = 9.8, PITCH = 60, S0 = 140, S1 = 280, OUTRO = 3.4, INTRO = .3, START = 1.8, MAX_T = 60;
let T, PLAN, OV, MOMENTS = [], skyZones = [];
const mppAt = z => 156543 * Math.cos(toRad(route[0].lat)) / Math.pow(2, z);
const rampTime = dz => 1.8 + .45 * Math.max(0, dz);    // gentle: about 2 s for speed alone, longer for a climb
// A zoom from za to zb at the calm pace: the mean metres per pixel along an eased change.
const meanMpp = (za, zb) => { let s = 0; for (let i = 0; i < 24; i++) s += mppAt(lerp(za, zb, smooth((i + .5) / 24))); return s / 24; };
function buildTiming() {
  const vNav = mppAt(Z_NAV) * S0, m = [];
  m.push({ d0: 0, d1: vNav * 1.3, secs: 2.6, z: Z_NAV, shape: 'in' });
  for (const h of D.highlights) m.push({ d0: h.d - vNav * 1, d1: h.d + vNav * 1.2, secs: 2.2, z: Z_NAV });
  // Dawn and dusk: the stretch with the sun near the horizon plays over about 5.5 s, looking up at the sky.
  skyZones = []; let z0 = null;
  for (let i = 0; i < route.length; i++) {
    const tw = route[i].sunEl > -8 && route[i].sunEl < 5;
    if (tw && z0 === null) z0 = route[i].d;
    if ((!tw || i === route.length - 1) && z0 !== null) { if (route[i].d - z0 > 50) skyZones.push({ d0: z0, d1: route[i].d }); z0 = null; }
  }
  const wet = d => { const w = weather(at(d).t); return w.known && (w.rain >= .1 || (w.code >= 51 && w.code <= 67)); };
  for (let i = 1; i <= 200; i++) { const a = L * (i - 1) / 200, b = L * i / 200; if (a > vNav * 4 && !wet(a) && wet(b)) skyZones.push({ d0: b - vNav, d1: b + vNav * 1.5 }); }
  for (const s of skyZones) { const secs = s.d1 - s.d0 > vNav * 3 ? 5 : 2.4; m.push({ d0: s.d0, d1: s.d1, secs, z: clamp(Math.log2(156543 * Math.cos(toRad(route[0].lat)) * S0 * secs / Math.max(1, s.d1 - s.d0)), Z_MIN + 1, Z_NAV) }); }
  m.push({ d0: Math.max(0, L - vNav), d1: L, secs: 2, z: Z_NAV, shape: 'out' });
  // Clip to the route and merge moments that touch.
  m.sort((a, b) => a.d0 - b.d0);
  MOMENTS = [];
  for (const x of m) {
    x.d0 = clamp(x.d0, 0, L); x.d1 = clamp(x.d1, 0, L);
    const last = MOMENTS[MOMENTS.length - 1];
    if (last && x.d0 <= last.d1 + vNav * .5) { if (x.shape) last.shape = x.shape; last.d1 = Math.max(last.d1, x.d1); last.secs = Math.max(last.secs + x.secs * .6, (last.d1 - last.d0) / mppAt(Math.min(last.z, x.z)) / S1); last.z = Math.min(last.z, x.z); }
    else MOMENTS.push({ ...x });
  }
  // The lowest the camera may need to fly: as low as possible, high enough for the minute.
  // Longer trips may run longer, up to a minute; a short drive stays short.
  const goal = clamp(12 + 7 * Math.log2(1 + L / 5000), 12, MAX_T) - INTRO - OUTRO;
  let zc = Z_NAV;
  if (totalTime(Z_NAV) > goal) { let lo = Z_MIN, hi = Z_NAV; for (let i = 0; i < 26; i++) { const mid = (lo + hi) / 2; if (totalTime(mid) > goal) hi = mid; else lo = mid; } zc = lo; }
  // Still over a minute (a very long trip with many moments): the moments themselves get a little shorter.
  for (let k = 0; k < 8 && totalTime(zc) > MAX_T - INTRO - OUTRO; k++) {
    const over = totalTime(zc) - (MAX_T - INTRO - OUTRO), soft = MOMENTS.filter(m => !m.shape && m.secs > 1.6);
    if (!soft.length) break;
    for (const m of soft) m.secs = Math.max(1.6, m.secs - over / soft.length);
  }
  PLAN = buildPlan(zc);
  T = INTRO + PLAN.end + OUTRO;
}
function legPlan(G, zA, zB, zc) {
  // Climb from zA towards zc and come down to zB, easing speed up to at most S1; p = how far.
  const lowZ = Math.min(zA, zB);
  const tryP = p => {
    const zp = lowZ - p * (lowZ - Math.min(lowZ, zc)), sp = S0 + p * (S1 - S0), ru = rampTime(zA - zp), rd = rampTime(zB - zp);
    const ramp = (za, r) => { let s = 0; for (let i = 0; i < 24; i++) { const b = smooth((i + .5) / 24); s += (S0 + (sp - S0) * b) * mppAt(za + (zp - za) * b) * r / 24; } return s; };
    return { zp, sp, ru, rd, dist: ramp(zA, ru) + ramp(zB, rd) };
  };
  const full = tryP(1);
  if (full.dist <= G) return { ...full, cruise: (G - full.dist) / (full.sp * mppAt(full.zp)), G };
  if (tryP(0).dist > G) return { short: true, G, secs: G / (S0 * meanMpp(zA, zB)), zA, zB };
  let lo = 0, hi = 1; for (let i = 0; i < 24; i++) { const mid = (lo + hi) / 2; if (tryP(mid).dist > G) hi = mid; else lo = mid; }
  return { ...tryP(lo), cruise: 0, G };
}
const legTime = l => l.short ? l.secs : l.ru + l.rd + l.cruise;
function totalTime(zc) {
  let t = 0;
  for (let i = 0; i < MOMENTS.length; i++) {
    t += MOMENTS[i].secs;
    if (i + 1 < MOMENTS.length) t += legTime(legPlan(Math.max(0, MOMENTS[i + 1].d0 - MOMENTS[i].d1), MOMENTS[i].z, MOMENTS[i + 1].z, zc));
  }
  return t;
}
// The whole flight sampled every 1/120 s: time, distance along the road, camera height.
function buildPlan(zc) {
  const dt = 1 / 120, ts = [], ds = [], zs = [];
  let t = 0, d = 0;
  const push = (z, dd) => { ts.push(t); ds.push(d); zs.push(z); t += dt; d += dd; };
  for (let i = 0; i < MOMENTS.length; i++) {
    const mo = MOMENTS[i], n = Math.max(1, Math.round(mo.secs / dt)), step = (mo.d1 - mo.d0) / n;
    // The arrow sets off gently and comes gently to a stop; elsewhere it keeps the calm pace.
    const shape = u => mo.shape === 'in' ? u * u : mo.shape === 'out' ? 1 - (1 - u) * (1 - u) : u;
    for (let k = 0; k < n; k++) { d = mo.d0 + (mo.d1 - mo.d0) * shape(k / n); push(mo.z, 0); }
    d = mo.d1;
    if (i + 1 === MOMENTS.length) break;
    const next = MOMENTS[i + 1], G = Math.max(0, next.d0 - mo.d1), l = legPlan(G, mo.z, next.z, zc), start = ds.length;
    if (l.short) { const k = Math.max(1, Math.round(l.secs / dt)); for (let j = 0; j < k; j++) { const z = lerp(mo.z, next.z, smooth(j / k)); push(z, S0 * mppAt(z) * dt); } }
    else {
      const phase = (za, r, up) => { const k = Math.max(1, Math.round(r / dt)); for (let j = 0; j < k; j++) { const b = up ? smooth(j / k) : 1 - smooth(j / k), z = za + (l.zp - za) * b; push(z, (S0 + (l.sp - S0) * b) * mppAt(z) * dt); } };
      phase(mo.z, l.ru, true);
      const kc = Math.round(l.cruise / dt); for (let j = 0; j < kc; j++) push(l.zp, l.sp * mppAt(l.zp) * dt);
      // Coming down: z goes from zp back to next.z.
      const k = Math.max(1, Math.round(l.rd / dt));
      for (let j = 0; j < k; j++) { const b = 1 - smooth(j / k), z = next.z + (l.zp - next.z) * b; push(z, (S0 + (l.sp - S0) * b) * mppAt(z) * dt); }
    }
    // Land exactly where the next moment starts.
    const got = d - mo.d1; if (got > 0) for (let j = start; j < ds.length; j++) ds[j] = mo.d1 + (ds[j] - mo.d1) * (G / got);
    d = next.d0;
  }
  ts.push(t); ds.push(L); zs.push(MOMENTS[MOMENTS.length - 1].z);
  return { ts, ds, zs, dt, end: t };
}
function planAt(t) { const u = clamp(t - INTRO, 0, PLAN.end), i = Math.min(PLAN.ts.length - 2, Math.floor(u / PLAN.dt)), f = clamp((u - PLAN.ts[i]) / PLAN.dt); return { d: lerp(PLAN.ds[i], PLAN.ds[i + 1], f), z: lerp(PLAN.zs[i], PLAN.zs[i + 1], f) }; }
function progress(t) { return planAt(t).d / L; }
function timeAt(d) { let lo = 0, hi = PLAN.ds.length - 1; while (hi - lo > 1) { const m = (lo + hi) >> 1; if (PLAN.ds[m] <= d) lo = m; else hi = m; } return INTRO + PLAN.ts[lo]; }
const travelEnd = () => INTRO + PLAN.end;

// ---------------- the arrow's path: the GPS track gently smoothed ----------------
const mercX = lon => lon * 20037508.34 / 180, mercY = lat => Math.log(Math.tan((90 + lat) * Math.PI / 360)) * 6378137;
const unX = x => x * 180 / 20037508.34, unY = y => 360 / Math.PI * Math.atan(Math.exp(y / 6378137)) - 90;
let SM;   // the route resampled every 8 m along its length and smoothed over ~40 m
function buildPath() {
  const step = 8, n = Math.max(2, Math.ceil(L / step) + 1), x = new Float64Array(n), y = new Float64Array(n);
  for (let i = 0; i < n; i++) { const p = at(Math.min(L, i * step)); x[i] = mercX(p.lon); y[i] = mercY(p.lat); }
  const sx = new Float64Array(n), sy = new Float64Array(n), r = 10, sig = 5;
  for (let i = 0; i < n; i++) { let a = 0, b = 0, w = 0; for (let j = -r; j <= r; j++) { const k = clamp(i + j, 0, n - 1), q = Math.exp(-j * j / (2 * sig * sig)); a += x[k] * q; b += y[k] * q; w += q; } sx[i] = a / w; sy[i] = b / w; }
  SM = { step, n, x: sx, y: sy };
}
function smAt(d) { const u = clamp(d / SM.step, 0, SM.n - 1), i = Math.min(SM.n - 2, Math.floor(u)), f = u - i; return [lerp(SM.x[i], SM.x[i + 1], f), lerp(SM.y[i], SM.y[i + 1], f)]; }
function smLonLat(d) { const [x, y] = smAt(d); return [unX(x), unY(y)]; }
function gauss(arr, sigma) {
  const res = [], n = arr.length, r = Math.ceil(sigma * 3);
  for (let i = 0; i < n; i++) { let s = 0, w = 0; for (let j = -r; j <= r; j++) { const k = clamp(i + j, 0, n - 1), q = Math.exp(-j * j / (2 * sigma * sigma)); s += arr[k] * q; w += q; } res.push(s / w); }
  return res;
}
let CAM;
function buildCamera() {
  buildPath();
  const N = Math.round(T * FPS) + 1, raw = { b: [], up: [] }, plan = [];
  let prevB = null;
  for (let i = 0; i < N; i++) {
    const pl = planAt(i / FPS), v = Math.max(1, (planAt((i + 1) / FPS).d - planAt((i - 1) / FPS).d) * FPS / 2); plan.push(pl);
    // Anticipate bends: look ahead about a second of travel (more when high up and fast).
    const K = clamp(v * 1.1, 60, 25000), a = smAt(pl.d - K * .2), b = smAt(pl.d + K);
    let br = toDeg(Math.atan2(b[0] - a[0], b[1] - a[1]));
    if (prevB !== null) { while (br - prevB > 180) br -= 360; while (br - prevB < -180) br += 360; }
    prevB = br; raw.b.push(br);
    raw.up.push(skyZones.some(z => pl.d >= z.d0 && pl.d <= z.d1) ? 1 : 0);
  }
  const b = gauss(raw.b, .9 * FPS), up = gauss(raw.up, .7 * FPS);
  CAM = plan.map((pl, i) => {
    const t = i / FPS, s = smooth((t - INTRO) / START);
    const moving = t > INTRO + .2 && t < travelEnd();
    return { d: pl.d, bearing: b[i], zoom: lerp(Z_NAV - 2.6, pl.z, s), pitch: lerp(40, PITCH + 4 * clamp((Z_NAV - pl.z) / 4), s) + 16 * up[i] * s, blur: moving ? 2 : 1 };
  });
}
function camera(t) {
  const k = CAM[clamp(Math.round(t * FPS), 0, CAM.length - 1)], d = planAt(t).d, [lon, lat] = smLonLat(d), p = at(d);
  // The camera keeps the arrow exactly in place on the smoothed path; its heading is smoothed.
  const cam = { center: [lon, lat], zoom: k.zoom, pitch: k.pitch, bearing: k.bearing, pad: 820, blur: k.blur };
  const o = ease((t - (T - OUTRO)) / 2.4);
  if (o > 0) {
    const db = ((OV.bearing - cam.bearing + 540) % 360) - 180;
    cam.center = [lerp(cam.center[0], OV.center[0], o), lerp(cam.center[1], OV.center[1], o)];
    cam.zoom = lerp(cam.zoom, OV.zoom, smooth(o * 1.1)); cam.pitch = lerp(cam.pitch, OV.pitch, o); cam.bearing += db * o; cam.pad = lerp(820, 0, o); cam.blur = 1;
  }
  return { ...cam, d, p: { ...p, lon, lat }, o };
}

// ---------------- the land, built from map data ----------------
// Heights from terrain tiles (real hills), shaded by the real sun; fields, woods, water, towns and
// roads from OpenStreetMap; 3D buildings with sun-cast shadows in towns.
const DEM = 'hejje://s3.amazonaws.com/elevation-tiles-prod/terrarium/{z}/{x}/{y}.png';
// Each map piece is downloaded once per video, however often the map asks for it: the hills and the
// 3D ground read the same heights, and zooming out and back in asks for the same pieces again.
const NET = new Map(), NET_MAX = 48e6; let netBytes = 0;
maplibregl.addProtocol('hejje', params => {
  const url = 'https://' + params.url.slice('hejje://'.length);
  let e = NET.get(url);
  if (e) { NET.delete(url); NET.set(url, e); }      // most recently used last
  else {
    e = { size: 0, data: fetch(url).then(r => { if (!r.ok) throw new Error(`${r.status} ${url}`); return r.arrayBuffer(); }) };
    e.data.then(b => { e.size = b.byteLength; netBytes += b.byteLength;
      for (const [k, v] of NET) { if (netBytes <= NET_MAX) break; if (v.size) { NET.delete(k); netBytes -= v.size; } } }, () => NET.delete(url));
    NET.set(url, e);
  }
  // A copy each time: the map hands the bytes it gets over to its workers.
  return e.data.then(b => ({ data: b.slice(0) }));
});
let TILES = null;   // the vector tiles' address, read once before the map starts
// Daylight colours. Night, dawn and dusk are mixed from these.
const SURF = { land: '#a8c27c', farm: '#b9cd86', grass: '#99c46a', wood: '#5b974b', park: '#88c264', urban: '#e1dacb', water: '#3d95d4',
  sand: '#e6d7a6', curb: '#ece8de', road: '#5e646b', minor: '#8b9096', b1: '#efe6d5', b2: '#d9a98b', b3: '#f3f0ea' };
function style() {
  const name = ['coalesce', ['get', 'name:en'], ['get', 'name_en'], ['get', 'name:latin'], ['get', 'name']];
  const cls = (...c) => ['in', ['get', 'class'], ['literal', c]];
  const w = (z0, w0, z1, w1) => ['interpolate', ['exponential', 1.7], ['zoom'], z0, w0, z1, w1];
  const major = cls('motorway', 'trunk', 'primary', 'secondary');
  return {
    // Changes show in the very frame they are made (no fading over wall-clock time), so every frame is exact.
    version: 8, glyphs: location.origin + '/glyphs/{fontstack}/{range}.pbf', transition: { duration: 0, delay: 0 },
    sources: {
      omt: { type: 'vector', tiles: TILES.tiles.map(u => u.replace(/^https:\/\//, 'hejje://')), minzoom: TILES.minzoom || 0, maxzoom: TILES.maxzoom || 14 },
      dem: { type: 'raster-dem', tiles: [DEM], encoding: 'terrarium', tileSize: 256, maxzoom: 14 },
      shade: { type: 'raster-dem', tiles: [DEM], encoding: 'terrarium', tileSize: 256, maxzoom: 14 },
      world: { type: 'geojson', data: { type: 'Polygon', coordinates: [[[-180, -85], [180, -85], [180, 85], [-180, 85], [-180, -85]]] } },
      all: { type: 'geojson', data: lineFC(null) },
      done: { type: 'geojson', data: doneLine(), lineMetrics: true },
      roadname: { type: 'geojson', data: EMPTY },
    },
    layers: [
      { id: 'bg', type: 'background', paint: { 'background-color': '#cfd6dc' } },
      { id: 'land', type: 'fill', source: 'world', paint: { 'fill-color': SURF.land, 'fill-antialias': false } },
      { id: 'land-tex', type: 'fill', source: 'world', paint: { 'fill-pattern': 'speckle', 'fill-opacity': .5, 'fill-antialias': false } },
      { id: 'farm', type: 'fill', source: 'omt', 'source-layer': 'landcover', filter: cls('farmland'), paint: { 'fill-color': SURF.farm } },
      { id: 'grass', type: 'fill', source: 'omt', 'source-layer': 'landcover', filter: cls('grass', 'scrub'), paint: { 'fill-color': SURF.grass } },
      { id: 'sand', type: 'fill', source: 'omt', 'source-layer': 'landcover', filter: cls('sand', 'bare_rock', 'rock'), paint: { 'fill-color': SURF.sand } },
      { id: 'wood', type: 'fill', source: 'omt', 'source-layer': 'landcover', filter: cls('wood', 'forest'), paint: { 'fill-color': SURF.wood } },
      { id: 'wood-tex', type: 'fill', source: 'omt', 'source-layer': 'landcover', filter: cls('wood', 'forest'), paint: { 'fill-pattern': 'canopy', 'fill-opacity': .85 } },
      { id: 'urban', type: 'fill', source: 'omt', 'source-layer': 'landuse', filter: cls('residential', 'commercial', 'industrial', 'retail', 'suburb', 'neighbourhood'), paint: { 'fill-color': SURF.urban, 'fill-opacity': .92 } },
      { id: 'park', type: 'fill', source: 'omt', 'source-layer': 'park', paint: { 'fill-color': SURF.park } },
      { id: 'water', type: 'fill', source: 'omt', 'source-layer': 'water', paint: { 'fill-color': SURF.water } },
      { id: 'river', type: 'line', source: 'omt', 'source-layer': 'waterway', minzoom: 10, paint: { 'line-color': SURF.water, 'line-width': w(10, .8, 17, 10) } },
      { id: 'hills', type: 'hillshade', source: 'shade', paint: { 'hillshade-illumination-anchor': 'map', 'hillshade-exaggeration': .6, 'hillshade-shadow-color': '#2a2418', 'hillshade-highlight-color': '#fff6e2', 'hillshade-accent-color': '#3c3324' } },
      { id: 'glow', type: 'circle', source: 'omt', 'source-layer': 'place', filter: cls('city', 'town'), layout: { visibility: 'none' },
        paint: { 'circle-color': '#ffb066', 'circle-blur': 1, 'circle-opacity': 0, 'circle-pitch-alignment': 'map', 'circle-pitch-scale': 'map',
          'circle-radius': ['interpolate', ['exponential', 2], ['zoom'], 6, ['match', ['get', 'class'], 'city', 22, 4], 13, ['match', ['get', 'class'], 'city', 2800, 520]] } },
      { id: 'minor', type: 'line', source: 'omt', 'source-layer': 'transportation', minzoom: 12.5, filter: cls('tertiary', 'minor', 'service'), layout: { 'line-cap': 'round', 'line-join': 'round' },
        paint: { 'line-color': SURF.minor, 'line-width': w(12.5, .8, 17, 11) } },
      { id: 'curb', type: 'line', source: 'omt', 'source-layer': 'transportation', minzoom: 8, filter: major, layout: { 'line-cap': 'round', 'line-join': 'round' },
        paint: { 'line-color': SURF.curb, 'line-width': w(8, 1.4, 17, 34) } },
      { id: 'road', type: 'line', source: 'omt', 'source-layer': 'transportation', minzoom: 8, filter: major, layout: { 'line-cap': 'round', 'line-join': 'round' },
        paint: { 'line-color': SURF.road, 'line-width': w(8, 1, 17, 28) } },
      { id: 'lanes', type: 'line', source: 'omt', 'source-layer': 'transportation', minzoom: 14, filter: major, layout: { 'line-join': 'round' },
        paint: { 'line-color': '#ffffff', 'line-opacity': .85, 'line-dasharray': [3, 3], 'line-width': w(14, .4, 17, 1.6) } },
      { id: 'bshadow', type: 'fill', source: 'omt', 'source-layer': 'building', minzoom: 14, paint: { 'fill-color': '#141820', 'fill-opacity': .26, 'fill-translate-anchor': 'map', 'fill-translate': [0, 0] } },
      { id: 'buildings', type: 'fill-extrusion', source: 'omt', 'source-layer': 'building', minzoom: 14,
        paint: { 'fill-extrusion-color': SURF.b1, 'fill-extrusion-height': ['coalesce', ['get', 'render_height'], 6], 'fill-extrusion-base': ['coalesce', ['get', 'render_min_height'], 0], 'fill-extrusion-opacity': 1, 'fill-extrusion-vertical-gradient': true } },
      { id: 'route-all', type: 'line', source: 'all', layout: { 'line-cap': 'round', 'line-join': 'round' }, paint: { 'line-color': '#ffffff', 'line-opacity': .4, 'line-width': w(9, 2, 17, 9) } },
      { id: 'route-glow', type: 'line', source: 'done', layout: { 'line-cap': 'round', 'line-join': 'round' }, paint: { 'line-gradient': doneGradient(0, GLOW), 'line-opacity': .42, 'line-blur': 8, 'line-width': w(9, 9, 17, 30) } },
      { id: 'route', type: 'line', source: 'done', layout: { 'line-cap': 'round', 'line-join': 'round' }, paint: { 'line-gradient': doneGradient(0, ROUTE), 'line-width': w(9, 3.5, 17, 10) } },
      // The road's name painted on the road ahead, facing the driver.
      { id: 'roadname', type: 'symbol', source: 'roadname', layout: { 'text-field': ['get', 'label'], 'text-font': ['Roboto-Bold'], 'text-size': 48, 'text-letter-spacing': .1, 'text-max-width': 30,
        'text-rotate': ['get', 'rot'], 'text-rotation-alignment': 'map', 'text-pitch-alignment': 'map', 'text-allow-overlap': true, 'text-ignore-placement': true },
        filter: ['!', ['get', 'high']], paint: { 'text-color': '#ffffff', 'text-opacity': 0, 'text-halo-color': 'rgba(0,0,0,.22)', 'text-halo-width': 1.5, 'text-halo-blur': 1 } },
      // From high up, painted letters would be too flat to read: the number stands upright by the road instead.
      { id: 'roadname-high', type: 'symbol', source: 'roadname', filter: ['get', 'high'], layout: { 'text-field': ['get', 'label'], 'text-font': ['Roboto-Bold'], 'text-size': 34, 'text-letter-spacing': .1,
        'text-anchor': 'left', 'text-offset': [.9, 0], 'text-allow-overlap': true, 'text-ignore-placement': true },
        paint: { 'text-color': '#ffffff', 'text-opacity': 0, 'text-halo-color': 'rgba(0,0,0,.5)', 'text-halo-width': 2, 'text-halo-blur': 1 } },
    ],
  };
}
// Small tileable textures, drawn once: tree crowns for woods, a fine speckle for open land.
function textures() {
  const make = (size, paint) => { const c = document.createElement('canvas'); c.width = c.height = size; const g = c.getContext('2d'); paint(g, size); return g.getImageData(0, 0, size, size); };
  const canopy = make(96, (g, s) => {
    for (let i = 0; i < 70; i++) {
      const x = rnd() * s, y = rnd() * s, r = 3 + rnd() * 5;
      for (const [ox, oy] of [[0, 0], [s, 0], [-s, 0], [0, s], [0, -s]]) {
        g.fillStyle = `rgba(24,58,22,${.35 + rnd() * .25})`; g.beginPath(); g.arc(x + ox + 1.5, y + oy + 1.5, r, 0, 7); g.fill();
        g.fillStyle = `rgba(${110 + rnd() * 40},${160 + rnd() * 40},${80 + rnd() * 30},${.35 + rnd() * .2})`; g.beginPath(); g.arc(x + ox - 1, y + oy - 1, r * .7, 0, 7); g.fill();
      }
    }
  });
  const speckle = make(64, (g, s) => {
    for (let i = 0; i < 260; i++) { const x = rnd() * s, y = rnd() * s; g.fillStyle = rnd() < .5 ? `rgba(40,70,20,${.08 + rnd() * .1})` : `rgba(255,250,210,${.06 + rnd() * .08})`; g.fillRect(x, y, 1 + rnd() * 2, 1 + rnd() * 2); }
  });
  map.addImage('canopy', canopy); map.addImage('speckle', speckle);
}
// The driven part of the route: the whole route is one line, laid out once; each frame only moves
// where its colour stops (and keeps the gaps where a private place was cut out empty).
const ROUTE = '#ff7a26', GLOW = '#ff8a3d', NONE = 'rgba(255,122,38,0)';
let DONE;
function doneLine() {
  const M = [0];
  for (let i = 1; i < route.length; i++) M.push(M[i - 1] + Math.hypot(mercX(route[i].lon) - mercX(route[i - 1].lon), mercY(route[i].lat) - mercY(route[i - 1].lat)));
  const tot = M[M.length - 1] || 1, gaps = [];
  for (let i = 1; i < route.length; i++) if (route[i].piece !== route[i - 1].piece) gaps.push([M[i - 1] / tot, M[i] / tot]);
  DONE = { M, tot, gaps };
  return { type: 'Feature', geometry: { type: 'LineString', coordinates: route.map(r => [r.lon, r.lat]) }, properties: {} };
}
// How far along the line (as the map measures it) the drive has got at d metres.
function doneAt(d) {
  let lo = 0, hi = route.length - 1; d = clamp(d, 0, L);
  while (hi - lo > 1) { const m = (lo + hi) >> 1; if (route[m].d <= d) lo = m; else hi = m; }
  const f = route[hi].d > route[lo].d ? (d - route[lo].d) / (route[hi].d - route[lo].d) : 0;
  return (DONE.M[lo] + f * (DONE.M[hi] - DONE.M[lo])) / DONE.tot;
}
function doneGradient(d, color) {
  const p = doneAt(d), out = ['step', ['line-progress'], p > 0 ? color : NONE];
  const add = (x, c) => { if (x <= (out.length > 3 ? out[out.length - 2] : 0)) out[out.length - 1] = c; else out.push(x, c); };
  for (const [a, b] of DONE.gaps) { if (a >= p) break; add(a, NONE); if (b >= p) break; add(b, color); }
  if (out[out.length - 1] !== NONE) add(Math.min(1, Math.max(p, 1e-9)), NONE);
  if (out.length < 5) out.push(1, NONE);
  return out;
}
function lineFC(upto) {
  const lines = []; let cur = [], piece = route[0].piece;
  for (const r of route) {
    if (upto != null && r.d > upto) break;
    if (r.piece !== piece) { if (cur.length > 1) lines.push(cur); cur = []; piece = r.piece; }
    cur.push([r.lon, r.lat]);
  }
  if (upto != null) { const p = at(upto); cur.push([p.lon, p.lat]); }
  if (cur.length > 1) lines.push(cur);
  return { type: 'Feature', geometry: { type: 'MultiLineString', coordinates: lines }, properties: {} };
}
function noiseCanvas(w, h) {
  const c = document.createElement('canvas'); c.width = w; c.height = h; const g = c.getContext('2d'), img = g.createImageData(w, h);
  const oct = [[6, .5], [12, .25], [24, .15], [48, .1]].map(([n, amp]) => { const v = []; for (let i = 0; i < n * n; i++) v.push(rnd()); return { n, amp, v }; });
  const val = (o, x, y) => { const n = o.n, a = x * n, b = y * n, x0 = Math.floor(a), y0 = Math.floor(b), tx = smooth(a - x0), ty = smooth(b - y0), q = (i, j) => o.v[((j % n + n) % n) * n + ((i % n + n) % n)];
    return lerp(lerp(q(x0, y0), q(x0 + 1, y0), tx), lerp(q(x0, y0 + 1), q(x0 + 1, y0 + 1), tx), ty); };
  for (let y = 0; y < h; y++) for (let x = 0; x < w; x++) { let v = 0; for (const o of oct) v += val(o, x / w, y / h * .5) * o.amp; const k = (y * w + x) * 4; img.data[k] = img.data[k + 1] = img.data[k + 2] = 255; img.data[k + 3] = Math.round(255 * smooth((v - .38) / .45)); }
  g.putImageData(img, 0, 0); return c;
}
// Draws the map until every tile it needs is in. Each drawing is asked for directly, so this keeps
// going when the screen isn't refreshing (the app in the background).
// A drawing made when everything was already in is the finished one, so most frames draw once.
const nap = () => document.hidden ? new Promise(r => { const ch = new MessageChannel(); ch.port1.onmessage = () => r(); ch.port2.postMessage(0); }) : sleep(16);
async function waitMap(warm) {
  const done = () => map.loaded() && map.areTilesLoaded() && (!map.terrain || map.terrain.sourceCache.sourceCache.loaded());
  const t0 = performance.now();
  map.redraw();
  // While fetching ahead nothing is filmed, so the map is drawn less often while pieces arrive.
  while (!done() && performance.now() - t0 < 20000) { await (warm ? sleep(60) : nap()); map.redraw(); }
}

// ---------------- light of that hour and that weather ----------------
function look(p, wx) {
  const el = p.sunEl, day = smooth((el - 1) / 10), tw = clamp(1 - Math.abs(el - .5) / 8.5), night = 1 - smooth((el + 9) / 8), cl = wx.cloud / 100;
  return { el, day, tw, night, cl, known: wx.known, golden: tw * (1 - cl * .65), rain: clamp(wx.rain / 1.5) + (wx.code >= 51 && wx.code <= 67 ? .25 : 0), fog: clamp((9000 - wx.vis) / 8000) };
}
// A day colour as it looks at that hour: deep blue night, warm dawn and dusk; cloud mutes it a little.
function tint(dayHex, k) {
  const d = hex(dayHex), g = (d[0] + d[1] + d[2]) / 3;
  const night = mix(mix(d, [g, g, g], .45).map(v => v * .22), [12, 20, 38], .4);
  const dusk = mix(d, [240, 160, 115], .28).map(v => v * .82);
  let c = k.day > 0 ? mix(dusk, d, k.day) : mix(night, dusk, smooth((k.el + 9) / 9));
  const gg = (c[0] + c[1] + c[2]) / 3; c = mix(c, [gg, gg, gg], k.cl * .18).map(v => v * (1 - k.cl * .08));
  return css(c.map(Math.round));
}
function skyColors(k) {
  const top = mix(mix(mix(hex('#02040a'), hex('#1b2850'), 1 - k.night), hex('#4a8bd0'), k.day), mix(hex('#121318'), hex('#a3adb7'), k.day), k.cl * .7);
  const hor = mix(mix(mix(mix(hex('#141c2c'), hex('#f0a37a'), k.tw * (1 - k.cl * .5)), hex('#cfe2f0'), k.day), mix(hex('#1e1d20'), hex('#c4c9cf'), k.day), k.cl * .55), hex('#2a2018'), k.night * k.cl * .5);
  return { top, hor };
}
let lastKey = '';
function applyLook(k, p) {
  // Restyling makes the map redo every building in view, so it happens only when the light changes
  // enough to see (on a long drive the sun moves a little every frame).
  const key = [k.day, k.tw, k.night, k.cl].map(v => v.toFixed(2)).join() + ',' + Math.round(k.el * 10); if (key === lastKey) return; lastKey = key;
  const set = (id, prop, v) => map.setPaintProperty(id, prop, v);
  for (const [id, prop, s] of [['land', 'fill-color', 'land'], ['farm', 'fill-color', 'farm'], ['grass', 'fill-color', 'grass'], ['sand', 'fill-color', 'sand'], ['wood', 'fill-color', 'wood'],
    ['urban', 'fill-color', 'urban'], ['park', 'fill-color', 'park'], ['water', 'fill-color', 'water'], ['river', 'line-color', 'water'], ['minor', 'line-color', 'minor'], ['curb', 'line-color', 'curb']]) set(id, prop, tint(SURF[s], k));
  set('road', 'line-color', k.night > .3 ? css(mix(hex('#3a2f26'), hex('#9b6a3a'), .6)) : tint(SURF.road, k));
  set('lanes', 'line-opacity', lerp(.85, .35, k.night));
  set('buildings', 'fill-extrusion-color', ['match', ['%', ['to-number', ['coalesce', ['id'], 0]], 3], 0, tint(SURF.b1, k), 1, tint(SURF.b2, k), tint(SURF.b3, k)]);
  set('wood-tex', 'fill-opacity', lerp(.25, .85, 1 - k.night)); set('land-tex', 'fill-opacity', lerp(.15, .5, 1 - k.night));
  // Towns glow only when the camera is low; from high up they would look like a scatter of dots.
  set('glow', 'circle-opacity', ['interpolate', ['linear'], ['zoom'], 10.5, ['match', ['get', 'class'], 'city', .4 * k.night, 0], 12.5, ['match', ['get', 'class'], 'city', .45 * k.night, .3 * k.night]]);
  map.setLayoutProperty('glow', 'visibility', k.night > .02 ? 'visible' : 'none');
  // The sun: hills shaded from where it really is, buildings casting shadows away from it.
  const up = clamp((k.el + 2) / 12), az = (p.sunAz + 360) % 360, len = clamp(16 / Math.tan(toRad(Math.max(k.el, 4))), 6, 70) * up * (1 - k.cl * .7);
  set('hills', 'hillshade-illumination-direction', az);
  set('hills', 'hillshade-exaggeration', lerp(.3, lerp(.9, .6, smooth((k.el - 5) / 30)), up) * (1 - k.cl * .5));
  set('hills', 'hillshade-shadow-color', css(mix(hex('#0b1020'), mix(hex('#4a2a1a'), hex('#2a2418'), k.day), up)));
  set('hills', 'hillshade-highlight-color', css(mix(hex('#ffc890'), hex('#fff6e2'), k.day), .65 * up));
  set('bshadow', 'fill-translate', [-Math.sin(toRad(az)) * len, Math.cos(toRad(az)) * len]);
  set('bshadow', 'fill-opacity', .3 * up * (1 - k.cl * .6));
  map.setLight({ anchor: 'map', position: [1.5, az, clamp(90 - Math.max(k.el, 4), 10, 86)], color: css(mix(hex('#ffcf9a'), hex('#ffffff'), k.day)), intensity: lerp(.15, .5, up) });
  const sky = skyColors(k);
  set('bg', 'background-color', css(sky.hor));
}
// Where the land starts, read off the map's own pixels. Reading pixels back makes the phone wait for
// the drawing to finish, so this is done during the fetch-ahead pass (every few frames) and the video
// frames in between use the line between those readings (groundAt).
let GROUND = [];
function groundAt(t) {
  if (GROUND.length < 2) return groundTop();
  let lo = 0, hi = GROUND.length - 1;
  if (t <= GROUND[0][0]) return GROUND[0][1];
  if (t >= GROUND[hi][0]) return GROUND[hi][1];
  while (hi - lo > 1) { const m = (lo + hi) >> 1; if (GROUND[m][0] <= t) lo = m; else hi = m; }
  const [ta, a] = GROUND[lo], [tb, b] = GROUND[hi];
  return lerp(a, b, (t - ta) / (tb - ta));
}
function groundTop() {
  pg.clearRect(0, 0, 27, 480); pg.drawImage(map.getCanvas(), 0, 0, 27, 480);
  const d = pg.getImageData(0, 0, 27, 480).data;
  for (let y = 0; y < 480; y++) { let a = 0; for (let x = 0; x < 27; x++) a += d[(y * 27 + x) * 4 + 3]; if (a / 27 > 200) return y * 4; }
  return 0;
}

// ---------------- brand marks ----------------
const SOLE = new Path2D('M47,78 C40.5,78 37,71.5 38.2,64 C39.2,57.5 42,53.5 42,47 C42,39 46.5,34 53.5,34 C61.5,34 66,40 65,48 C64.2,54.5 61,58.5 59.8,65 C58.5,72.5 54,78 47,78 Z');
const FEET_TOES = [[44, 27.5, 4.6], [52.8, 23.6, 3.5], [60, 24.2, 3], [66.2, 27, 2.6], [70.6, 31.6, 2.2]];
function feet(g, x, y, h, color) { // the 👣 mark, bottom-left at (x, y)
  const F = [{ sx: -.5, rot: 4, tx: -44.5, ty: -28.5 }, { sx: .5, rot: -4, tx: -26, ty: -33 }];
  g.save(); g.translate(x, y - h); g.scale(h / 36, h / 36); g.fillStyle = color;
  for (const f of F) { g.save(); g.translate(f.tx + 54.5, f.ty + 49.5); g.rotate(toRad(f.rot)); g.scale(f.sx, .5); g.translate(-54.5, -49.5); g.fill(SOLE); for (const [cx, cy, r] of FEET_TOES) { g.beginPath(); g.arc(cx, cy, r, 0, 7); g.fill(); } g.restore(); }
  g.restore();
}
const LOGO = { x: 44, y: 60, w: 0, h: 72 };
function logo(a) {
  fx.save(); fx.globalAlpha = a; fx.shadowColor = 'rgba(0,0,0,.45)'; fx.shadowBlur = 18;
  fx.font = '700 58px Mallige'; fx.fillStyle = '#ffffff'; fx.textBaseline = 'alphabetic';
  const tx = LOGO.x, base = LOGO.y + 50, w = fx.measureText(D.brand).width;
  fx.fillText(D.brand, tx, base); fx.shadowBlur = 10; feet(fx, tx + w + 6, base, 30, '#ff8a3d');
  fx.restore();
  LOGO.w = w + 50;
}

// ---------------- names: the road painted on the road, the nearest village or town ----------------
// Read from the map tiles while the map is fetched before filming, so nothing extra is downloaded
// and every frame agrees. Inside a city only the road is named; high up only towns are.
const latinName = p => p['name:en'] || p.name_en || p['name:latin'] || p.name || '';
// The road's number when it has one ("NH 48"), otherwise its name.
function roadText(p, refOnly) {
  const refs = String(p.ref || '').split(';').map(s => s.trim()).filter(Boolean);
  const ref = refs.find(r => /^(NH|SH|MDR)/i.test(r)) || refs[0];
  if (ref) return ref.replace(/^([A-Za-z]+)[\s-]*(\d)/, '$1 $2');
  return refOnly ? null : latinName(p) || null;
}
// Distance in metres from (lon, lat) to a polyline [[lon, lat], ...].
function nearLine(lon, lat, line) {
  const kx = 111320 * Math.cos(toRad(lat)), ky = 110540; let best = Infinity;
  for (let i = 1; i < line.length; i++) {
    const ax = (line[i - 1][0] - lon) * kx, ay = (line[i - 1][1] - lat) * ky, bx = (line[i][0] - lon) * kx, by = (line[i][1] - lat) * ky;
    const dx = bx - ax, dy = by - ay, l2 = dx * dx + dy * dy, u = l2 > 0 ? clamp(-(ax * dx + ay * dy) / l2) : 0;
    best = Math.min(best, Math.hypot(ax + u * dx, ay + u * dy));
  }
  return best;
}
const metres = (a, b, lat) => Math.hypot((a[0] - b[0]) * 111320 * Math.cos(toRad(lat)), (a[1] - b[1]) * 110540);
const SEEN = { roads: [], places: new Map() };
// One look at the map around the arrow (while fetching): which road it is on, which places are near.
function collect(t) {
  const pl = planAt(t), [lon, lat] = smLonLat(pl.d), high = pl.z < 13, tol = clamp(mppAt(pl.z) * 3, 15, 400);
  let key = null, best = tol;
  for (const f of map.querySourceFeatures('omt', { sourceLayer: 'transportation_name' })) {
    const g = f.geometry, lines = g.type === 'LineString' ? [g.coordinates] : g.type === 'MultiLineString' ? g.coordinates : [];
    for (const line of lines) { const dd = nearLine(lon, lat, line); if (dd < best) { const k = roadText(f.properties, high); if (k) { best = dd; key = k; } } }
  }
  for (const f of map.querySourceFeatures('omt', { sourceLayer: 'place' })) {
    const p = f.properties, n = latinName(p); if (!n || f.geometry.type !== 'Point') continue;
    const xy = f.geometry.coordinates, id = n + '|' + xy[0].toFixed(3) + '|' + xy[1].toFixed(3);
    if (!SEEN.places.has(id)) SEEN.places.set(id, { name: n, cls: p.class, lon: xy[0], lat: xy[1] });
  }
  SEEN.roads.push({ t, d: pl.d, z: pl.z, key });
}
let ROAD_EVENTS = [], START_NAME = null, END_NAME = null;
const HL_WINDOWS = () => D.highlights.map(h => [timeAt(h.d) - .3, timeAt(h.d) + 2.9]);
const ROAD_SECS = 3;
function planNames() {
  const hl = HL_WINDOWS(), busy = (a, b) => hl.some(([x, y]) => a < y && b > x);
  // Roads: a change counts once the new road holds for a while (high up, only numbered roads are read).
  let cur = null, cand = null, cT = 0, cD = 0, n = 0;
  const changes = [];
  for (const s of SEEN.roads) {
    if (!s.key) continue;
    if (s.key === cur) { cand = null; continue; }
    if (s.key !== cand) { cand = s.key; cT = s.t; cD = s.d; n = 1; } else n++;
    if (n >= 4 && s.d - cD >= 100) { cur = cand; changes.push({ t: Math.max(cT, INTRO + .8), text: cur }); cand = null; }
  }
  ROAD_EVENTS = [];
  for (const e of changes) {
    let s = e.t; const last = ROAD_EVENTS[ROAD_EVENTS.length - 1];
    if (last && s < last.s + ROAD_SECS + .3) s = last.s + ROAD_SECS + .3;
    for (const [x, y] of hl) if (s < y && s + ROAD_SECS > x) s = y + .2;
    if (s - e.t > 5 || s + ROAD_SECS > travelEnd() - .5) continue;      // too late to be about this road
    if (last && last.text === e.text) continue;
    // Painted far enough ahead that the arrow doesn't reach it while it shows.
    const pl = planAt(s), high = pl.z < 14, pace = (planAt(s + .1).d - pl.d) / .1 / mppAt(pl.z);
    const d = pl.d + mppAt(pl.z) * (high ? clamp(pace * 2.4, 260, 640) : clamp(pace * 3.8, 480, 1000)), [lon, lat] = smLonLat(d), a = smAt(d - 30), b = smAt(d + 30);
    ROAD_EVENTS.push({ s, text: e.text, lon, lat, high, rot: toDeg(Math.atan2(b[0] - a[0], b[1] - a[1])) });
  }
  // Start and end: the names the app knows, else the most precise nearby name from the map.
  const nameNear = d => {
    const [lon, lat] = smLonLat(d); let best = null, bs = Infinity;
    for (const p of SEEN.places.values()) {
      const dd = metres([p.lon, p.lat], [lon, lat], lat), lim = p.cls === 'city' ? 15000 : p.cls === 'town' ? 6000 : 3000;
      if (!['city', 'town', 'village', 'suburb', 'quarter', 'neighbourhood', 'hamlet'].includes(p.cls) || dd > lim) continue;
      const score = dd / lim; if (score < bs) { bs = score; best = p.name; }
    }
    return best;
  };
  START_NAME = D.startName || nameNear(0);
  END_NAME = D.endName || nameNear(L);
  planPlaceNames();
}
// Shows this frame's names on the map (only touching the map when something changes).
let shownRoad = null;
function applyNames(t, c) {
  const road = ROAD_EVENTS.find(e => t >= e.s && t < e.s + ROAD_SECS) || null;
  if (road !== shownRoad) { shownRoad = road; map.getSource('roadname').setData(road ? { type: 'Feature', geometry: { type: 'Point', coordinates: [road.lon, road.lat] }, properties: { label: road.text, rot: road.rot, high: road.high } } : EMPTY); }
  const ra = road ? smooth((t - road.s) / .5) * (1 - smooth((t - road.s - ROAD_SECS + .6) / .6)) * (1 - c.o) : 0;
  map.setPaintProperty('roadname', 'text-opacity', ra * .92); map.setPaintProperty('roadname-high', 'text-opacity', ra);
}
const EMPTY = { type: 'FeatureCollection', features: [] };

// ---------------- place names: always at least four in the picture ----------------
// Worked out for the whole video before filming (every 0.1 s), so every frame agrees: the nearest,
// biggest places in view are named where they are; a name stays while it fits and fades out when it
// leaves; when fewer than four places are in view, the nearest ones just outside are named at the
// edge of the picture, pointing towards them.
const NAME_MIN = 4, NAME_STEP = .1, NAME_FADE = .4, NAME_HOLD = 2.5;
const RANK = { city: 0, town: 1, village: 2, suburb: 2, quarter: 3, neighbourhood: 3, hamlet: 4 };
const RANK_WEIGHT = [.35, .6, 1, 1.3, 1.6];
let NAMES = [], NAME_BOXES = [], NAME_STATS = null;
const nameFont = p => `500 ${p.cls === 'city' ? 38 : p.cls === 'town' ? 34 : 30}px ${SANS}`;
const NAME_W = new Map();
function nameWidth(p) {
  const k = p.cls + '|' + p.name;
  if (!NAME_W.has(k)) { fx.font = nameFont(p); fx.letterSpacing = '0.5px'; NAME_W.set(k, fx.measureText(p.name).width); fx.letterSpacing = '0px'; }
  return NAME_W.get(k);
}
// Places seen on the map, one per name (the biggest kind wins when a name repeats nearby).
function namePool() {
  const byName = new Map();
  for (const p of SEEN.places.values()) {
    if (!(p.cls in RANK)) continue;
    const same = (byName.get(p.name) || []).find(o => metres([o.lon, o.lat], [p.lon, p.lat], p.lat) < 3000);
    if (!same) { byName.set(p.name, [...(byName.get(p.name) || []), { ...p, rank: RANK[p.cls], key: p.name + '|' + p.lon.toFixed(3) }]); continue; }
    if (RANK[p.cls] < same.rank) Object.assign(same, { cls: p.cls, rank: RANK[p.cls], lon: p.lon, lat: p.lat });
  }
  const pool = [].concat(...byName.values()), grid = new Map(), cell = .1;
  for (const p of pool) { const k = Math.floor(p.lon / cell) + ',' + Math.floor(p.lat / cell); if (!grid.has(k)) grid.set(k, []); grid.get(k).push(p); }
  return { pool, near(lon, lat, r) {
    const out = [], dLat = r / 110540, dLon = r / (111320 * Math.cos(toRad(lat)));
    for (let x = Math.floor((lon - dLon) / cell); x <= Math.floor((lon + dLon) / cell); x++)
      for (let y = Math.floor((lat - dLat) / cell); y <= Math.floor((lat + dLat) / cell); y++) for (const p of grid.get(x + ',' + y) || []) out.push(p);
    return out;
  } };
}
// The camera of time t, as the frame will have it (without drawing).
function aim(t) {
  const c = camera(t);
  map.jumpTo({ center: c.center, zoom: c.zoom, pitch: c.pitch, bearing: c.bearing, padding: { top: c.pad, bottom: 0, left: 0, right: 0 } });
  try { if (map.terrain) map.transform.elevation = map.terrain.getElevationForLngLatZoom(map.transform.center, map.transform.tileZoom); } catch (e) { /* drawn without */ }
  return c;
}
function horizonY() { try { return clamp(H / 2 - map.transform.getHorizon(), 0, H); } catch (e) { return 0; } }
// What names must keep clear of at time t: the logo, the arrow, the road paint, highlight labels, the cards.
function nameObstacles(t, c) {
  const o = [box(20, 30, Math.max(LOGO.w, 260) + 30, 120)], q = map.project([c.p.lon, c.p.lat]);
  if (c.o < 1) o.push(box(q.x - 80, q.y - 80, 160, 160));
  if (t < INTRO + 3.4) o.push(box(W / 2 - 320, H - 280, 640, 120));
  if (t > T - OUTRO + .9) o.push(box(W / 2 - 360, H - 430, 720, 430));
  const road = ROAD_EVENTS.find(e => t >= e.s - .2 && t < e.s + ROAD_SECS + .2);
  if (road) {
    const r = map.project([road.lon, road.lat]); fx.font = `700 ${road.high ? 34 : 48}px ${SANS}`; const w = fx.measureText(road.text).width * 1.15;
    o.push(road.high ? box(r.x, r.y - 30, w + 40, 60) : box(r.x - w / 2 - 30, r.y - 50, w + 60, 100));
  }
  for (const h of D.highlights) {
    const th = timeAt(h.d), end = t > T - OUTRO + 1;
    if (!end && (t < th - .4 || t > th + 3)) continue;
    const r = map.project([h.lon, h.lat]);
    o.push(end ? box(r.x - 300, r.y - 120, 600, 240) : box(r.x - 440, r.y - 210, 880, 420));
  }
  return o;
}
const fits = (b, list) => !list.some(o => hits(b, o, 14));
function mapBox(p, top) {
  const q = map.project([p.lon, p.lat]), w = nameWidth(p) + 16;
  if (!isFinite(q.x) || !isFinite(q.y)) return null;
  const b = box(q.x - w / 2, q.y - 24, w, 48);
  return b.x >= 24 && b.x + b.w <= W - 24 && b.y >= top && b.y + b.h <= H - 110 ? b : null;
}
// Where a place outside the picture is named: on the edge, in its direction from the arrow.
// cam: the arrow's place and point on screen, and the camera's heading.
function edgeAt(p, cam, top) {
  const kx = Math.cos(toRad(cam.lat)), rel = toRad(toDeg(Math.atan2((p.lon - cam.lon) * kx, p.lat - cam.lat)) - cam.bearing);
  let dx = Math.sin(rel), dy = -Math.cos(rel);
  if (dy > .35) { dx = Math.sign(dx || 1); dy = .35; }       // behind the camera: low on its side
  const x0 = 40, x1 = W - 40, y0 = top + 10, y1 = H - 300;
  let s = Infinity;
  if (dx > 1e-6) s = Math.min(s, (x1 - cam.ax) / dx); if (dx < -1e-6) s = Math.min(s, (x0 - cam.ax) / dx);
  if (dy > 1e-6) s = Math.min(s, (y1 - cam.ay) / dy); if (dy < -1e-6) s = Math.min(s, (y0 - cam.ay) / dy);
  if (!isFinite(s) || s < 0) return null;
  const ex = clamp(cam.ax + dx * s, x0, x1), ey = clamp(cam.ay + dy * s, y0, y1), w = nameWidth(p) + 50;
  const side = ex <= x0 + 1 ? 'left' : ex >= x1 - 1 ? 'right' : 'top';
  const bx = side === 'left' ? x0 : side === 'right' ? x1 - w : clamp(ex - w / 2, x0, x1 - w);
  return { side, b: box(bx, clamp(ey - 24, y0, y1 - 48), w, 48), dx, dy };
}
// Edge names point from the arrow; when the arrow is out of the picture (the closing swing), from its middle.
const camOf = c => {
  const a = map.project([c.p.lon, c.p.lat]);
  if (a.x > 0 && a.x < W && a.y > 0 && a.y < H) return { lon: c.p.lon, lat: c.p.lat, bearing: c.bearing, ax: a.x, ay: a.y };
  return { lon: c.center[0], lat: c.center[1], bearing: c.bearing, ax: W / 2, ay: H / 2 + c.pad / 2 };
};
function planPlaceNames() {
  const P = namePool(), S = [];
  // First where every place is at each moment (and whether it is clear of everything else on screen).
  for (let i = 0; i * NAME_STEP <= T + 1e-6; i++) {
    const t = i * NAME_STEP, c = aim(t), z = c.zoom, top = Math.max(horizonY() + 40, 150), obs = nameObstacles(t, c), cam = camOf(c);
    const maxRank = z >= 14.5 ? 4 : z >= 13 ? 3 : z >= 11.5 ? 2 : 1, from = [c.p.lon, c.p.lat];
    const view = new Map(), onScreen = new Set();
    // The start and end cards already name where the drive starts and ends.
    const carded = n => (t < INTRO + 3.4 && n === START_NAME) || (t > T - OUTRO + .9 && n === END_NAME);
    const look = (r, lo, hi, k) => { for (const p of P.near(c.p.lon, c.p.lat, r)) if (p.rank >= lo && p.rank <= hi && !onScreen.has(p.key) && !carded(p.name)) {
      const b = mapBox(p, top); if (!b) continue; onScreen.add(p.key);
      if (fits(b, obs)) view.set(p.key, { p, b, score: metres([p.lon, p.lat], from, c.p.lat) * RANK_WEIGHT[p.rank] * k });
    } };
    look(clamp(mppAt(z) * 4000, 5000, 400000), 0, maxRank, 1);
    look(clamp(mppAt(z) * 2000, 4000, 200000), maxRank + 1, maxRank + 1, 3);   // one size smaller: keeps names up while climbing
    look(clamp(mppAt(z) * 1200, 3000, 60000), maxRank + 2, 4, 5);              // smaller still, only nearby
    S.push({ t, cam, top, obs, view, onScreen, maxRank, z });
  }
  // How long each place stays clear from each moment on, so a name only comes up if it can stay a while.
  for (let i = S.length - 1; i >= 0; i--) { S[i].run = new Map(); for (const k of S[i].view.keys()) S[i].run.set(k, 1 + (i + 1 < S.length ? S[i + 1].run.get(k) || 0 : 0)); }
  // Then the choice, moment by moment.
  const open = new Map(); NAMES = [];
  let low = Infinity, short = 0; const under = [];
  const close = (k, t) => { const o = open.get(k); NAMES.push({ p: o.p, edge: o.edge, a: o.a, b: t }); open.delete(k); };
  const longEnough = Math.round(1.5 / NAME_STEP);
  for (const st of S) {
    const { t, cam, top, obs, view, onScreen } = st, boxes = [];
    for (const [k, o] of [...open].sort((a, b) => a[1].a - b[1].a)) {
      const steady = view.has(k) && st.run.get(k) >= longEnough;
      const b = o.edge ? (steady ? null : edgeAt(o.p, cam, top)?.b) : view.get(k)?.b;
      if (b && fits(b, obs) && fits(b, boxes)) { boxes.push(b); o.box = b; } else close(k, t);
    }
    const count = () => [...open.values()].filter(o => !o.edge).length;
    const cands = [...view.values()].filter(v => !open.has(v.p.key)).map(v => ({ ...v, run: st.run.get(v.p.key) }));
    const addMap = pass => {
      for (const v of cands.filter(v => v.run >= pass).sort((a, b) => a.score - b.score)) {
        if (open.has(v.p.key) || !fits(v.b, boxes)) continue;
        if (count() >= NAME_MIN) {
          if (pass < longEnough) break;
          // A much better place may take over from the weakest name once that has been up a while.
          const weak = [...open].filter(([k, o]) => !o.edge && t - o.a >= NAME_HOLD && view.has(k)).map(([k, o]) => ({ k, o, score: view.get(k).score })).sort((a, b) => b.score - a.score)[0];
          if (!weak || v.score > weak.score * .45) break;
          close(weak.k, t); const at = boxes.indexOf(weak.o.box); if (at >= 0) boxes.splice(at, 1);
          if (!fits(v.b, boxes)) continue;
        }
        if (pass < longEnough && open.size >= NAME_MIN) break;
        boxes.push(v.b); open.set(v.p.key, { p: v.p, edge: false, a: t, box: v.b });
      }
    };
    const addEdge = () => {
      const from = [cam.lon, cam.lat], outside = P.near(cam.lon, cam.lat, clamp(mppAt(st.z) * 12000, 20000, 600000))
        .filter(p => !open.has(p.key) && !onScreen.has(p.key) && p.rank <= Math.max(st.maxRank, 2) && !((t < INTRO + 3.4 && p.name === START_NAME) || (t > T - OUTRO + .9 && p.name === END_NAME)))
        .map(p => ({ p, score: metres([p.lon, p.lat], from, cam.lat) * RANK_WEIGHT[p.rank] })).sort((a, b) => a.score - b.score);
      for (const { p } of outside) {
        if (open.size >= NAME_MIN) break;
        const e = edgeAt(p, cam, top);
        if (!e || !fits(e.b, obs) || !fits(e.b, boxes)) continue;
        boxes.push(e.b); open.set(p.key, { p, edge: true, a: t, box: e.b });
      }
    };
    // Places that can stay at least 1.5 s first; four in view: the edge names step aside.
    addMap(longEnough);
    if (count() >= NAME_MIN) { for (const [k, o] of [...open]) if (o.edge && t - o.a >= 1.5) close(k, t); }
    // Fewer: the nearest places outside are named at the edge, and only then shorter-lived places in view.
    if (open.size < NAME_MIN) addEdge();
    if (open.size < NAME_MIN) addMap(5);
    if (open.size < NAME_MIN) addMap(1);
    if (open.size < NAME_MIN) under.push(+t.toFixed(1));
    low = Math.min(low, open.size); if (open.size < NAME_MIN) short++;
  }
  for (const k of [...open.keys()]) close(k, T + 1);
  const brief = NAMES.filter(n => n.b - n.a < 1);
  NAME_STATS = { names: NAMES.length, fewest: low, samplesUnder4: short, under, under1s: brief.length, briefEdge: brief.filter(n => n.edge).length, briefAt: brief.slice(0, 30).map(n => +n.a.toFixed(1)) };
}
// Draws this frame's place names (and keeps their boxes for the highlight labels to avoid).
function drawNames(t, c) {
  NAME_BOXES = [];
  const top = Math.max(horizonY() + 40, 150);
  for (const n of NAMES) {
    if (t < n.a - NAME_FADE || t > n.b + NAME_FADE) continue;
    const a = smooth((t - n.a + NAME_FADE / 2) / NAME_FADE) * (1 - smooth((t - n.b + NAME_FADE / 2) / NAME_FADE));
    if (a < .01) continue;
    fx.save(); fx.globalAlpha = a * .95; fx.font = nameFont(n.p); fx.letterSpacing = '0.5px'; fx.fillStyle = '#ffffff';
    fx.shadowColor = 'rgba(0,0,0,.55)'; fx.shadowBlur = 10; fx.shadowOffsetY = 1; fx.textBaseline = 'middle';
    if (!n.edge) {
      const q = map.project([n.p.lon, n.p.lat]); fx.textAlign = 'center'; fx.fillText(n.p.name, q.x, q.y);
      const w = nameWidth(n.p) + 16; NAME_BOXES.push(box(q.x - w / 2, q.y - 24, w, 48));
    } else {
      const e = edgeAt(n.p, camOf(c), top);
      if (e) {
        const { b, side } = e, cy = b.y + 24, tri = (x, y, ang) => { fx.save(); fx.translate(x, y); fx.rotate(ang); fx.beginPath(); fx.moveTo(8, 0); fx.lineTo(-6, -7); fx.lineTo(-6, 7); fx.closePath(); fx.fill(); fx.restore(); };
        fx.textAlign = 'left';
        if (side === 'left') { tri(b.x + 10, cy, Math.PI); fx.fillText(n.p.name, b.x + 30, cy); }
        else if (side === 'right') { fx.fillText(n.p.name, b.x + 4, cy); tri(b.x + b.w - 10, cy, 0); }
        else { tri(b.x + 10, cy, Math.atan2(e.dy, e.dx)); fx.fillText(n.p.name, b.x + 30, cy); }
        NAME_BOXES.push(b);
      }
    }
    fx.restore();
  }
}
// A small card with where the drive starts, and where it ends beside the total.
function placeCard(name, a, y, end) {
  if (!name || a <= 0) return null;
  fx.font = `500 30px ${SANS}`; fx.letterSpacing = '0px'; const w = fx.measureText(name).width + 96, b = box((W - w) / 2, y, w, 66);
  fx.save(); fx.globalAlpha = a; fx.fillStyle = 'rgba(10,12,16,.55)'; fx.strokeStyle = 'rgba(255,255,255,.14)'; fx.lineWidth = 1.5;
  fx.beginPath(); fx.roundRect(b.x, b.y, b.w, b.h, 33); fx.fill(); fx.stroke();
  fx.beginPath(); fx.arc(b.x + 38, b.y + 33, 8, 0, 7);
  if (end) { fx.fillStyle = '#ff7a26'; fx.fill(); } else { fx.strokeStyle = '#ffffff'; fx.lineWidth = 3.5; fx.stroke(); }
  fx.fillStyle = '#ffffff'; fx.textAlign = 'left'; fx.textBaseline = 'middle'; fx.fillText(name, b.x + 64, b.y + 34);
  fx.restore(); return b;
}

// ---------------- labels that never overlap ----------------
function box(x, y, w, h) { return { x, y, w, h }; }
function hits(a, b, pad = 10) { return a.x < b.x + b.w + pad && b.x < a.x + a.w + pad && a.y < b.y + b.h + pad && b.y < a.y + a.h + pad; }
function measure(item) {
  fx.font = `600 19px ${SANS}`; fx.letterSpacing = '3px'; const wk = fx.measureText(item.key).width;
  fx.font = `500 36px ${SANS}`; fx.letterSpacing = '0px'; const wv = fx.measureText(item.value).width;
  fx.font = `400 21px ${SANS}`; const ww = item.where ? fx.measureText(item.where).width : 0;
  return { w: Math.max(wk, wv, ww) + 44, h: item.where ? 118 : 88 };
}
// Places each label at the first free spot around its point (near first, then a little away with a
// thin line back). A label that fits nowhere is left out; its dot stays.
function layout(items, obstacles) {
  const placed = [], safe = box(28, 28, W - 56, H - 56);
  for (const it of items) {
    const { w, h } = measure(it), spots = [];
    for (const r of [24, 70, 130]) spots.push([r, -h / 2], [-r - w, -h / 2], [r, -h - r * .6], [-r - w, -h - r * .6], [r, r * .6], [-r - w, r * .6], [-w / 2, -h - r], [-w / 2, r]);
    let chosen = null;
    for (const [dx, dy] of spots) {
      const b = box(it.x + dx, it.y + dy, w, h);
      if (b.x < safe.x || b.y < safe.y || b.x + b.w > safe.x + safe.w || b.y + b.h > safe.y + safe.h) continue;
      if (obstacles.some(o => hits(b, o)) || placed.some(p => hits(b, p.b))) continue;
      chosen = b; break;
    }
    if (chosen) placed.push({ it, b: chosen });
  }
  return placed;
}
function drawLabel({ it, b }) {
  fx.save(); fx.globalAlpha = it.a;
  const cx = clamp(it.x, b.x, b.x + b.w), cy = clamp(it.y, b.y, b.y + b.h);
  if (Math.hypot(cx - it.x, cy - it.y) > 30) { fx.strokeStyle = 'rgba(255,255,255,.55)'; fx.lineWidth = 1.5; fx.beginPath(); fx.moveTo(it.x, it.y); fx.lineTo(cx, cy); fx.stroke(); }
  fx.fillStyle = 'rgba(10,12,16,.55)'; fx.strokeStyle = 'rgba(255,255,255,.14)'; fx.lineWidth = 1.5; fx.beginPath(); fx.roundRect(b.x, b.y, b.w, b.h, 22); fx.fill(); fx.stroke();
  fx.textAlign = 'left'; fx.textBaseline = 'alphabetic';
  fx.font = `600 19px ${SANS}`; fx.letterSpacing = '3px'; fx.fillStyle = 'rgba(255,255,255,.62)'; fx.fillText(it.key, b.x + 22, b.y + 33);
  fx.font = `500 36px ${SANS}`; fx.letterSpacing = '0px'; fx.fillStyle = '#ffffff'; fx.fillText(it.value, b.x + 22, b.y + 72);
  if (it.where) { fx.font = `400 21px ${SANS}`; fx.fillStyle = 'rgba(255,255,255,.6)'; fx.fillText(it.where, b.x + 22, b.y + 102); }
  fx.restore();
}

// ---------------- where a highlight happened: the road and the nearest place ----------------
// Read from the map tiles already loaded for the close-up, so nothing extra is fetched.
const WHERE = new Map();
function whereOf(h) {
  if (WHERE.has(h)) return WHERE.get(h);
  const kx = 111320 * Math.cos(toRad(h.lat)), ky = 110540;
  const dist = (lon, lat) => Math.hypot((lon - h.lon) * kx, (lat - h.lat) * ky);
  const segDist = (a, b) => {
    const ax = (a[0] - h.lon) * kx, ay = (a[1] - h.lat) * ky, bx = (b[0] - h.lon) * kx, by = (b[1] - h.lat) * ky;
    const dx = bx - ax, dy = by - ay, l2 = dx * dx + dy * dy, u = l2 > 0 ? clamp(-(ax * dx + ay * dy) / l2) : 0;
    return Math.hypot(ax + u * dx, ay + u * dy);
  };
  let road = null, best = 70;
  for (const f of map.querySourceFeatures('omt', { sourceLayer: 'transportation_name' })) {
    const g = f.geometry, lines = g.type === 'LineString' ? [g.coordinates] : g.type === 'MultiLineString' ? g.coordinates : [];
    for (const line of lines) for (let i = 1; i < line.length; i++) {
      const d = segDist(line[i - 1], line[i]);
      if (d < best) { const k = roadText(f.properties); if (k) { best = d; road = k; } }
    }
  }
  let place = null, near = 9000;
  for (const f of map.querySourceFeatures('omt', { sourceLayer: 'place' })) {
    const p = f.properties; if (!['city', 'town', 'village', 'suburb', 'hamlet', 'neighbourhood', 'quarter'].includes(p.class) || f.geometry.type !== 'Point') continue;
    const d = dist(...f.geometry.coordinates), n = latinName(p);
    if (n && d < near) { near = d; place = n; }
  }
  const text = [road, place && (near < 800 ? place : `${D.near} ${place}`)].filter(Boolean).join(' · ');
  const out = text || null;
  if (out) WHERE.set(h, out);
  return out;
}
function totalBox(a) {
  if (a <= 0) return null;
  fx.font = `600 22px ${SANS}`; fx.letterSpacing = '4px'; const wk = fx.measureText(D.total.key.toUpperCase()).width;
  fx.font = `500 76px ${SANS}`; fx.letterSpacing = '0px'; const wv = fx.measureText(D.total.value).width;
  const w = Math.max(wk, wv) + 80, b = box((W - w) / 2, H - 300, w, 170);
  fx.save(); fx.globalAlpha = a; fx.fillStyle = 'rgba(10,12,16,.55)'; fx.strokeStyle = 'rgba(255,255,255,.14)'; fx.lineWidth = 1.5;
  fx.beginPath(); fx.roundRect(b.x, b.y, b.w, b.h, 34); fx.fill(); fx.stroke(); fx.textAlign = 'center';
  fx.font = `600 22px ${SANS}`; fx.letterSpacing = '4px'; fx.fillStyle = 'rgba(255,255,255,.62)'; fx.fillText(D.total.key.toUpperCase(), W / 2, b.y + 52);
  fx.font = `500 76px ${SANS}`; fx.letterSpacing = '0px'; fx.fillStyle = '#ffffff'; fx.fillText(D.total.value, W / 2, b.y + 132);
  fx.restore(); return b;
}
// Labels during the drive appear beside their point, stay put on screen for 2 s, then fade.
const PINNED = new Map();
function highlights(t, c, arrowAt) {
  const end = clamp((t - (T - OUTRO + 1.5)) / .7), items = [], dots = [], live = [];
  for (const h of D.highlights) {
    if (c.d < h.d - 1 && end <= 0) continue;
    const q = map.project([h.lon, h.lat]);
    const since = t - timeAt(h.d), pop = clamp(since / .35);
    if (q.x > -50 && q.x < W + 50 && q.y > 0 && q.y < H + 50 && !dots.some(o => Math.hypot(o.x - q.x, o.y - q.y) < 22)) dots.push({ x: q.x, y: q.y, a: Math.max(pop, end), r: 8 + (1 - pop) * 10 });
    if (end > 0) { if (q.x > -50 && q.x < W + 50 && q.y > 0 && q.y < H + 50) items.push({ x: q.x, y: q.y, a: end, key: h.key.toUpperCase(), value: h.value }); continue; }
    const a = clamp((since + .2) / .25) * (1 - clamp((since - 2.5) / .4)) * (1 - clamp(c.o * 2));
    if (a > .005 && since > -.2 && since < 2.9) live.push({ h, q, a });
  }
  for (const d of dots) { fx.save(); fx.globalAlpha = d.a; fx.fillStyle = '#ffffff'; fx.strokeStyle = '#ff7a26'; fx.lineWidth = 4; fx.shadowColor = 'rgba(0,0,0,.5)'; fx.shadowBlur = 8; fx.beginPath(); fx.arc(d.x, d.y, d.r, 0, 7); fx.fill(); fx.stroke(); fx.restore(); }
  const obstacles = [box(LOGO.x, LOGO.y, LOGO.w, LOGO.h), ...NAME_BOXES];
  if (arrowAt) obstacles.push(box(arrowAt.x - 50, arrowAt.y - 50, 100, 100));
  for (const { h, q, a } of live) {
    let pin = PINNED.get(h);
    if (!pin) {
      const it = { x: q.x, y: q.y, key: h.key.toUpperCase(), value: h.value, where: whereOf(h) };
      const placed = layout([it], [...obstacles, ...[...PINNED.values()].map(p => p.b)])[0];
      if (!placed) continue;
      pin = placed; PINNED.set(h, pin);
    }
    drawLabel({ it: { ...pin.it, x: pin.b.x, y: pin.b.y, a }, b: pin.b });
  }
  if (end > 0) { obstacles.push(box(W / 2 - 330, H - 410, 660, 390), ...dots.map(d => box(d.x - 12, d.y - 12, 24, 24))); layout(items, obstacles).forEach(drawLabel); }
}

// ---------------- one frame ----------------
// Moves the map to time t and draws it; everything over the map is drawn by draw().
async function mapAt(t, warm) {
  const c = camera(t), p = c.p, wx = weather(p.t), k = look(p, wx);
  map.jumpTo({ center: c.center, zoom: c.zoom, pitch: c.pitch, bearing: c.bearing, padding: { top: c.pad, bottom: 0, left: 0, right: 0 } });
  if (!warm) {
    applyLook(k, p); map.setPaintProperty('route', 'line-gradient', doneGradient(c.d, ROUTE)); map.setPaintProperty('route-glow', 'line-gradient', doneGradient(c.d, GLOW)); applyNames(t, c);
  }
  await waitMap(warm);
  return { c, p, k };
}
async function frame(t, warm) {
  const { c, p, k } = await mapAt(t, warm);
  if (warm) GROUND.push([t, groundTop()]);
  else { draw(t, c, p, k); compose(map.getCanvas()); }
  return c;
}
// Motion blur where the ground rushes past: the map is drawn at n moments across half a frame and
// averaged; the sky, names and labels are drawn once, sharp, at the frame's own moment.
const blurC = mk(), bg = blurC.getContext('2d');
async function blurredFrame(t, n) {
  bg.clearRect(0, 0, W, H);
  for (let j = 0; j < n; j++) {
    await mapAt(t + (j / (n - 1) - .5) * .5 / FPS, false);
    bg.globalAlpha = j === 0 ? 1 : 1 / (j + 1); bg.drawImage(map.getCanvas(), 0, 0, W, H);
  }
  bg.globalAlpha = 1;
  const c = aim(t), p = c.p, k = look(p, weather(p.t));
  // Only the camera moved: nothing needs drawing, so drop the map's own redraw that moving asks for.
  if (map._frameRequest) { map._frameRequest.abort(); map._frameRequest = null; }
  draw(t, c, p, k); compose(blurC);
}
// Layers that change only with the light are drawn again only when it changes.
const cloudC = document.createElement('canvas'); cloudC.width = W; cloudC.height = 1; const cg = cloudC.getContext('2d');
const vigC = mk(), vg = vigC.getContext('2d');
let gradeKey = '', vigKey = '';
function draw(t, c, p, k) {
  fx.clearRect(0, 0, W, H); sk.clearRect(0, 0, W, H);
  const gy = groundAt(t), hy = gy > 4 ? gy : 0, { top, hor } = skyColors(k);
  let g;
  // The sky sits behind the land: hills and towns cut into it.
  g = sk.createLinearGradient(0, 0, 0, Math.max(hy, 200) + 120); g.addColorStop(0, css(top)); g.addColorStop(.6, css(mix(top, hor, .55))); g.addColorStop(1, css(hor));
  sk.fillStyle = g; sk.fillRect(0, 0, W, H);
  if (hy > 4) {
    const rel = ((p.sunAz - c.bearing + 540) % 360) - 180, fovx = map.transform.fov * W / H, sx = W / 2 + rel / fovx * W, sy = hy - p.sunEl / map.transform.fov * H * .9;
    const glow = clamp(1 - Math.abs(p.sunEl - 2) / 12) * (1 - k.cl * .5);
    if (glow > .01) {
      g = sk.createRadialGradient(sx, sy, 0, sx, sy, W * 1.1);
      g.addColorStop(0, `rgba(255,214,160,${.85 * glow})`); g.addColorStop(.2, `rgba(255,168,110,${.45 * glow})`); g.addColorStop(.55, `rgba(232,122,122,${.12 * glow})`); g.addColorStop(1, 'rgba(232,122,122,0)');
      sk.save(); sk.globalCompositeOperation = 'screen'; sk.fillStyle = g; sk.fillRect(0, 0, W, hy + 60); sk.restore();
    }
    if (p.sunEl > -.9) { sk.save(); sk.globalAlpha = clamp((p.sunEl + .9) / 1.5) * (1 - k.cl * .7); sk.fillStyle = '#fff6e4'; sk.shadowColor = '#ffd08a'; sk.shadowBlur = 60; sk.beginPath(); sk.arc(sx, sy, 22, 0, 7); sk.fill(); sk.restore(); }
    const sa = k.known ? k.night * clamp(1 - k.cl / .6) : 0;       // stars only when we know the night was clear
    if (sa > .01) for (const [x, y, r, ph, b] of stars) { const yy = y * hy; sk.fillStyle = `rgba(255,250,240,${sa * (.3 + .55 * b) * (.75 + .25 * Math.sin(t * 2.2 + ph)) * clamp((hy - yy) / 80)})`; sk.beginPath(); sk.arc(x, yy, r, 0, 7); sk.fill(); }
    if (k.cl > .05) {
      const tint2 = mix(mix(mix(hex('#3b3330'), hex('#f2a985'), k.golden), hex('#f6f8fa'), k.day), hex('#8c939b'), k.cl * k.day * .5);
      const tmp = cloudC, tg = cg, ch = Math.max(1, Math.round(hy));
      if (tmp.height !== ch) tmp.height = ch; else tg.clearRect(0, 0, W, ch);
      tg.globalCompositeOperation = 'source-over';
      const off = ((c.bearing / 360) * 2048 + t * 16) % 1024;
      for (let i = -1; i < 2; i++) tg.drawImage(CLOUD, i * 1024 - off + W / 2, hy * .05, 1024, hy * .9);
      tg.globalCompositeOperation = 'source-in'; tg.fillStyle = css(tint2); tg.fillRect(0, 0, W, hy);
      sk.save(); sk.globalAlpha = clamp(k.cl * 1.1) * .75; sk.drawImage(tmp, 0, 0); sk.restore();
    }
    // A light haze where land meets sky gives depth without washing the colours out.
    g = fx.createLinearGradient(0, hy - 30, 0, hy + 300); g.addColorStop(0, css(hor, .8)); g.addColorStop(.3, css(hor, .35)); g.addColorStop(1, css(hor, 0));
    fx.fillStyle = g; fx.fillRect(0, hy - 30, W, 330);
  }
  if (k.fog > .02) { fx.fillStyle = css(hor, k.fog * .3); fx.fillRect(0, 0, W, H); }
  if (k.rain > .03 && c.o < 1) {
    fx.save(); fx.strokeStyle = `rgba(215,225,240,${clamp(k.rain) * .32 * (1 - c.o)})`; fx.lineWidth = 1.3; fx.lineCap = 'round';
    for (const [x, y, s] of rain) { const yy = (y + t * 2600 * s) % H, xx = (x - t * 260 * s + W * 2) % W; fx.beginPath(); fx.moveTo(xx, yy); fx.lineTo(xx - 6 * s, yy + 36 * s); fx.stroke(); }
    fx.restore();
  }
  const gTop = mix(mix(hex('#2d4f9a'), hex('#ff9a5e'), k.golden), hex('#9cc0ff'), k.day * (1 - k.golden)), gBot = mix(mix(hex('#1b2d5a'), hex('#ffc27a'), k.golden), hex('#ffe0b4'), k.day * (1 - k.golden));
  const gk = css(gTop) + css(gBot);
  if (gk !== gradeKey) {
    gradeKey = gk; gr.clearRect(0, 0, W, H);
    g = gr.createLinearGradient(0, 0, 0, H); g.addColorStop(0, css(gTop, .38)); g.addColorStop(1, css(gBot, .32)); gr.fillStyle = g; gr.fillRect(0, 0, W, H);
  }
  const vk = lerp(.45, .22, k.day).toFixed(3);
  if (vk !== vigKey) {
    vigKey = vk; vg.clearRect(0, 0, W, H);
    g = vg.createRadialGradient(W / 2, H * .56, H * .34, W / 2, H * .56, H * .85); g.addColorStop(0, 'rgba(0,0,0,0)'); g.addColorStop(1, `rgba(0,0,0,${vk})`);
    vg.fillStyle = g; vg.fillRect(0, 0, W, H);
  }
  fx.drawImage(vigC, 0, 0);
  const arrowAlpha = 1 - smooth((t - (T - OUTRO + 1.1)) / .9);
  const arrowAt = c.o < 1 && arrowAlpha > 0 ? arrow(t, c, arrowAlpha) : null;
  logo(clamp((t - .2) / .6));
  const endA = clamp((t - (T - OUTRO + 1.3)) / .7);
  totalBox(endA); placeCard(END_NAME, endA, H - 392, true);
  placeCard(START_NAME, clamp((t - .6) / .5) * (1 - clamp((t - (INTRO + 2.8)) / .5)), H - 250, false);
  drawNames(t, c);
  highlights(t, c, arrowAt);
  if (t > T - 2.4) { fx.save(); fx.globalAlpha = clamp((t - (T - 2.4)) / .8) * .55; fx.font = `400 17px ${SANS}`; fx.fillStyle = '#ffffff'; fx.textAlign = 'center'; fx.fillText(D.credit, W / 2, H - 44); fx.restore(); }
  const fi = clamp(t / .5); if (fi < 1) { fx.fillStyle = `rgba(0,0,0,${1 - fi})`; fx.fillRect(0, 0, W, H); }
}

function arrow(t, c, alpha) {
  const p = c.p, q = map.project([p.lon, p.lat]), mpp = 156543 * Math.cos(toRad(p.lat)) / Math.pow(2, c.zoom), dd = clamp(mpp * 45, 25, 2500);
  const a = smAt(c.d - dd), b = smAt(c.d + dd), qa = map.project([unX(a[0]), unY(a[1])]), qb = map.project([unX(b[0]), unY(b[1])]);
  const ang = Math.atan2(qb.y - qa.y, qb.x - qa.x) + Math.PI / 2;
  fx.save(); fx.globalAlpha = alpha * clamp((t - .3) / .5); fx.translate(q.x, q.y);
  const g = fx.createRadialGradient(0, 0, 0, 0, 0, 80); g.addColorStop(0, 'rgba(255,170,100,.5)'); g.addColorStop(1, 'rgba(255,170,100,0)');
  fx.fillStyle = g; fx.beginPath(); fx.arc(0, 0, 80, 0, 7); fx.fill();
  fx.rotate(ang); fx.scale(1, .82);
  fx.shadowColor = 'rgba(0,0,0,.5)'; fx.shadowBlur = 16; fx.shadowOffsetY = 5;
  fx.beginPath(); fx.moveTo(0, -30); fx.lineTo(22, 24); fx.lineTo(0, 13); fx.lineTo(-22, 24); fx.closePath();
  fx.fillStyle = '#ffffff'; fx.fill(); fx.shadowColor = 'transparent'; fx.lineWidth = 3; fx.strokeStyle = '#ff9a4d'; fx.lineJoin = 'round'; fx.stroke();
  fx.restore();
  return { x: q.x, y: q.y };
}
function compose(land) {
  og.globalCompositeOperation = 'source-over'; og.fillStyle = '#000'; og.fillRect(0, 0, W, H);
  og.drawImage(skyC, 0, 0);
  og.filter = 'saturate(1.12) contrast(1.04)'; og.drawImage(land, 0, 0, W, H); og.filter = 'none';
  og.globalCompositeOperation = 'soft-light'; og.drawImage(grC, 0, 0);
  og.globalCompositeOperation = 'source-over'; og.drawImage(fxC, 0, 0);
}


// ---------------- encoding ----------------
async function pickCodec() {
  if (typeof VideoEncoder === 'undefined') return null;
  for (const [codec, kind] of [['avc1.640028', 'avc'], ['avc1.4d0028', 'avc'], ['avc1.42e028', 'avc'], ['vp09.00.40.08', 'vp9']]) {
    const config = { codec, width: W, height: H, bitrate: 10_000_000, framerate: FPS, latencyMode: 'quality' };
    if (kind === 'avc') config.avc = { format: 'avc' };
    try { const s = await VideoEncoder.isConfigSupported(config); if (s.supported) return { config, kind }; } catch (e) { /* try the next */ }
  }
  return null;
}
function toBase64(bytes) {
  let s = ''; for (let i = 0; i < bytes.length; i += 0x8000) s += String.fromCharCode.apply(null, bytes.subarray(i, i + 0x8000));
  return btoa(s);
}
// Progress goes to the app a few times a second, not every frame.
let lastReport = 0;
function report(x, stage) { const now = performance.now(); if (now - lastReport > 150 || x >= 1) { lastReport = now; Android.progress(x, stage); } }
async function run() {
  try {
    D = JSON.parse(Android.data());
    route = D.route.map(r => ({ lon: r[0], lat: r[1], d: r[2], t: r[3], piece: r[4], sunEl: r[5], sunAz: r[6] }));
    L = route[route.length - 1].d;
    if (!(L > 50)) throw new Error('short');
    const codec = await pickCodec(); if (!codec) { Android.fail('unsupported'); return; }
    await document.fonts.load('700 58px Mallige');
    for (let i = 0; i < 360; i++) stars.push([rnd() * W, rnd(), rnd() * 1.5 + .4, rnd() * 6.28, rnd()]);
    for (let i = 0; i < 280; i++) rain.push([rnd() * W, rnd() * H, rnd() * .6 + .7, rnd()]);
    CLOUD = noiseCanvas(512, 192);
    buildTiming();
    TILES = await (await fetch('https://tiles.openfreemap.org/planet')).json();
    map = new maplibregl.Map({ container: 'map', style: style(), center: [route[0].lon, route[0].lat], zoom: Z_NAV - 2.6, pitch: 40, maxPitch: 80, interactive: false, attributionControl: false,
      preserveDrawingBuffer: true, fadeDuration: 0, pixelRatio: 1, maxTileCacheSize: 1500 });
    await new Promise((res, rej) => { map.on('load', res); map.on('error', e => { if (!map.loaded()) rej(e.error || new Error('map')); }); });
    textures(); map.setTerrain({ source: 'dem', exaggeration: 1.5 });
    let w = 180, e = -180, s = 90, n = -90; for (const r of route) { w = Math.min(w, r.lon); e = Math.max(e, r.lon); s = Math.min(s, r.lat); n = Math.max(n, r.lat); }
    const ov = map.cameraForBounds([[w, s], [e, n]], { padding: { top: 260, bottom: 500, left: 130, right: 130 }, bearing: 0 });
    OV = { center: [ov.center.lng, ov.center.lat], zoom: Math.min(ov.zoom, 15), pitch: 0, bearing: 0 };
    buildCamera();
    const frames = Math.min(Math.round(T * FPS), D.limitFrames || Infinity);   // limitFrames: tests only
    // Fetch the map along the way first, so drawing never waits mid-shot, and read the names on it.
    const step = D.stills ? 12 : 6;
    for (let f = 0; f < frames; f += step) { const t = f / FPS; await frame(t, true); if (t <= travelEnd()) collect(t); report(.2 * f / frames, 'map'); }
    planNames();
    if (D.stills) { for (const t of (D.stills === 'highlights' ? D.highlights.map(h => timeAt(h.d) + .3) : D.stills)) { await frame(t, false); await window.__shot(t); } Android.done('stills', T); return; }   // tests only
    const muxer = new Mp4Muxer.Muxer({
      target: new Mp4Muxer.StreamTarget({ onData: (data, position) => Android.chunk(toBase64(data), position), chunked: true, chunkSize: 2 ** 20 }),
      video: { codec: codec.kind, width: W, height: H, frameRate: FPS }, fastStart: false, firstTimestampBehavior: 'offset',
    });
    let failed = null;
    const enc = new VideoEncoder({ output: (chunk, meta) => muxer.addVideoChunk(chunk, meta), error: err => { failed = err; } });
    enc.configure(codec.config);
    for (let f = 0; f < frames; f++) {
      if (failed) throw failed;
      const n = D.forceBlur || CAM[clamp(f, 0, CAM.length - 1)].blur;   // forceBlur: tests only
      if (n <= 1) await frame(f / FPS, false); else await blurredFrame(f / FPS, n);
      const vf = new VideoFrame(out, { timestamp: Math.round(f * 1e6 / FPS), duration: Math.round(1e6 / FPS) });
      enc.encode(vf, { keyFrame: f % (FPS * 2) === 0 }); vf.close();
      while (enc.encodeQueueSize > 2) await new Promise(r => { const go = () => { enc.removeEventListener('dequeue', go); r(); }; enc.addEventListener('dequeue', go); setTimeout(go, 40); });
      report(.2 + .8 * (f + 1) / frames, 'video');
    }
    await enc.flush(); if (failed) throw failed;
    muxer.finalize();
    Android.done(codec.kind, T);
  } catch (err) {
    Android.fail(String(err && err.message || err));
  }
}
run();
