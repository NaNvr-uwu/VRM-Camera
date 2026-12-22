// Keeps every file on the phone so the app opens without internet. Raise V with each release.
const V = 'head-v1';
const FILES = ['./', 'index.html', 'manifest.webmanifest', 'icon-192.png', 'icon-512.png', 'tracker-worker.js', 'vision_bundle.js', 'vision_wasm_internal.js', 'vision_wasm_internal.wasm', 'face_landmarker.bin', 'mediabunny.js', 'three/three.module.min.js', 'three/three.core.min.js', 'three/GLTFLoader.js', 'three/BufferGeometryUtils.js'];
self.addEventListener('install', e => e.waitUntil(caches.open(V).then(c => c.addAll(FILES.map(f => new Request(f, { cache: 'reload' })))).then(() => self.skipWaiting())));
self.addEventListener('activate', e => e.waitUntil(caches.keys().then(k => Promise.all(k.filter(n => n !== V && n.startsWith('head-')).map(n => caches.delete(n)))).then(() => self.clients.claim())));
self.addEventListener('fetch', e => {
  if (e.request.method !== 'GET' || new URL(e.request.url).origin !== location.origin) return;
  e.respondWith(caches.open(V).then(c => c.match(e.request, { ignoreSearch: true })).then(r => r || fetch(e.request)));
});
