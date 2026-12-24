// Clears away the retired web version, which phones saved for offline use, and then removes itself.
// Keep this file: a phone that has not opened the page since then still asks for it.
self.addEventListener('install', () => self.skipWaiting());
self.addEventListener('activate', e => e.waitUntil((async () => {
  for (const name of await caches.keys()) if (name.startsWith('head-')) await caches.delete(name);
  await self.registration.unregister();
  for (const page of await self.clients.matchAll({ type: 'window', includeUncontrolled: true })) page.navigate(page.url).catch(() => {});
})()));
