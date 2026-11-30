(() => {
  const calls = new Map();

  function invoke(operation, payload = {}) {
    return new Promise((resolve, reject) => {
      const id = crypto.randomUUID();
      calls.set(id, { resolve, reject, chunks: [] });
      NativeKurd.invoke(id, operation, JSON.stringify(payload));
    });
  }

  window.KurdNative = {
    receive(id, chunk, last, error) {
      const call = calls.get(id);
      if (!call) return;
      call.chunks.push(chunk);
      if (!last) return;
      calls.delete(id);
      const text = call.chunks.join('');
      if (error) call.reject(new Error(text));
      else {
        try { call.resolve(JSON.parse(text)); }
        catch { call.reject(new Error('پاسخ برنامه نامعتبر است.')); }
      }
    },
    control: invoke,
    fetch: (url, subscription) => invoke('fetch', { url, subscription })
  };

  const storageListeners = [];
  const messageListeners = [];
  const database = new Promise((resolve, reject) => {
    const request = indexedDB.open('KurdVPN', 1);
    request.onupgradeneeded = () => request.result.createObjectStore('settings');
    request.onsuccess = () => resolve(request.result);
    request.onerror = () => reject(new Error('حافظهٔ محلی باز نشد.'));
  });

  async function settings(mode, operation) {
    const db = await database;
    return new Promise((resolve, reject) => {
      const session = db.transaction('settings', mode);
      const result = operation(session.objectStore('settings'));
      session.oncomplete = () => resolve(result);
      session.onabort = () => reject(new Error('دسترسی به حافظهٔ محلی ناموفق بود.'));
    });
  }

  function update(changes) {
    for (const listener of storageListeners) listener(changes, 'local');
  }

  window.chrome = {
    storage: {
      local: {
        get: keys => settings('readonly', store => {
          const values = {};
          for (const key of [keys].flat()) {
            const request = store.get(key);
            request.onsuccess = () => {
              if (request.result !== undefined) values[key] = request.result;
            };
          }
          return values;
        }),
        async set(items) {
          await settings('readwrite', store => {
            for (const [key, value] of Object.entries(items)) store.put(value, key);
          });
          update(Object.fromEntries(Object.entries(items).map(([key, newValue]) => [key, { newValue }])));
        },
        async remove(key) {
          await settings('readwrite', store => { store.delete(key); });
          update({ [key]: {} });
        }
      },
      onChanged: { addListener: listener => storageListeners.push(listener) }
    },
    permissions: { request: async () => true, contains: async () => true },
    runtime: {
      id: 'ir.kurdvpn.android',
      getURL: path => new URL(path, location.origin + '/').href,
      openOptionsPage: () => { location.href = 'dashboard.html'; },
      onMessage: { addListener: listener => messageListeners.push(listener) },
      sendMessage: message => new Promise(resolve => {
        if (!messageListeners[0]?.(message, { id: 'ir.kurdvpn.android', url: location.href }, resolve)) resolve(null);
      })
    }
  };
})();
