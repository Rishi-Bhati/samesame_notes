// loro-crdt's "browser" entry reads its wasm with a synchronous XMLHttpRequest, which a service worker never sees,
// so the installed app could not start offline. The "bundler" entry loads the same wasm with fetch.
config.resolve = config.resolve || {};
config.resolve.alias = Object.assign({}, config.resolve.alias, { 'loro-crdt$': 'loro-crdt/bundler' });
config.experiments = Object.assign({}, config.experiments, { asyncWebAssembly: true });
