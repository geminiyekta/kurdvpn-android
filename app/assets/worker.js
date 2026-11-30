import {
  bestNodes, detachSubscription, FREE_FEEDS, githubRaw, importNodes, LIMIT, nodeKey,
  parseNode, pickFreeCandidates, subscriptionAddress, syncSubscription
} from './profiles.mjs';

const storage = chrome.storage.local;
let mutations = Promise.resolve();
let testing = false;
let switching = false;
const syncing = new Set();

async function api(path, payload = {}) {
  return KurdNative.control(path, payload);
}

async function current() {
  const status = await api('/status');
  const { active } = await storage.get('active');
  if (status.route) {
    return { state: status.route.alive ? 'connected' : 'interrupted', bridge: true, active: status.route };
  }
  if (active) await storage.remove('active');
  return { state: 'idle', bridge: true };
}

async function connect() {
  if (switching) throw new Error('اتصال دیگری در حال پردازش است.');
  switching = true;
  try {
    const { nodes = [], masters = [], selection = {} } = await storage.get(['nodes', 'masters', 'selection']);
    const mode = selection.mode || 'v2ray';
    const profile = masters.find(item => item.id === selection.master);
    const candidates = selection.node === 'best' ? bestNodes(nodes).slice(0, mode === 'chain' ? 1 : 3)
      : nodes.filter(item => item.id === selection.node && item.node);
    if (mode !== 'v2ray' && !profile) throw new Error('پروفایل Master DNS را انتخاب کنید.');
    if (mode !== 'master' && !candidates.length) throw new Error('یک کانفیگ یا کانفیگ سالمِ آزموده‌شده انتخاب کنید.');
    let route, lastError;
    for (const candidate of mode === 'master' ? [null] : candidates) {
      try {
        route = await api('/connect', { mode, node: candidate?.node, profile,
          label: [candidate?.label, mode !== 'v2ray' && profile?.label].filter(Boolean).join(' + ') });
        break;
      } catch (error) {
        lastError = error;
      }
    }
    if (!route) throw lastError;
    await storage.set({ active: route });
    return current();
  } finally {
    switching = false;
  }
}

async function disconnect() {
  if (switching) throw new Error('اتصال دیگری در حال پردازش است.');
  await api('/disconnect');
  await storage.remove('active');
  return current();
}

async function fetchFeed(url, subscription = false) {
  return KurdNative.fetch(url, subscription);
}

function enqueue(operation) {
  const result = mutations.then(operation);
  mutations = result.catch(() => {});
  return result;
}

async function updateNodes(change) {
  return enqueue(async () => {
    const { nodes = [] } = await storage.get('nodes');
    const { rows, summary } = change(nodes);
    await storage.set({ nodes: rows });
    return summary ?? {};
  });
}

async function fetchFreeCandidates({ count }) {
  if (!Number.isInteger(count) || count < 1 || count > LIMIT) throw new Error('تعداد کانفیگ معتبر نیست.');
  await api('/status');
  const fetched = await Promise.allSettled(FREE_FEEDS.map(async source => ({
    source, payload: await fetchFeed(source)
  })));
  const feeds = fetched.filter(item => item.status === 'fulfilled').map(item => item.value);
  if (!feeds.length) throw new Error('هیچ‌یک از منابع GitHub پاسخ نداد.');
  const { nodes = [] } = await storage.get('nodes');
  const budget = Math.min(LIMIT, Math.max(32, count * 4));
  return { candidates: pickFreeCandidates(feeds, nodes, budget) };
}

async function testFreeBatch({ candidates }) {
  if (testing) throw new Error('آزمون دیگری در حال اجرا است.');
  if (!Array.isArray(candidates) || candidates.length < 1 || candidates.length > 4) {
    throw new Error('فهرست آزمون معتبر نیست.');
  }
  testing = true;
  try {
    const jobs = candidates.map(({ raw, source }) => {
      if (!FREE_FEEDS.includes(source)) throw new Error('منبع کانفیگ معتبر نیست.');
      return { raw, source, ...parseNode(raw) };
    });
    const results = await Promise.allSettled(jobs.map(async row => ({
      ...row, health: { ...await api('/test', { node: row.node, fallback: true, quick: true }), at: Date.now() }
    })));
    if (results.every(item => item.status === 'rejected')) {
      throw new Error('هسته به آزمون کانفیگ‌های رایگان پاسخ نداد.');
    }
    return await updateNodes(nodes => {
      const known = new Set(nodes.map(nodeKey));
      const rows = [...nodes];
      let added = 0;
      for (const result of results) {
        if (result.status !== 'fulfilled' || !result.value.health.ok || rows.length >= LIMIT) continue;
        const key = nodeKey(result.value);
        if (known.has(key)) continue;
        known.add(key);
        rows.push({ id: crypto.randomUUID(), ...result.value });
        added++;
      }
      return { rows, summary: { added, truncated: rows.length >= LIMIT } };
    });
  } finally {
    testing = false;
  }
}

async function updateSubscription({ id, url, label }) {
  const subscriptionId = id || crypto.randomUUID();
  if (syncing.has(subscriptionId)) throw new Error('این اشتراک در حال به‌روزرسانی است.');
  syncing.add(subscriptionId);
  try {
    const saved = await storage.get('subscriptions');
    const previous = saved.subscriptions?.find(item => item.id === id);
    if (id && !previous) throw new Error('اشتراک پیدا نشد.');
    const address = subscriptionAddress(url ?? previous?.url);
    if (!await chrome.permissions.contains({ origins: [address.origin] })) {
      throw new Error('اجازهٔ دسترسی به دامنهٔ اشتراک لازم است.');
    }
    const payload = await fetchFeed(address.url, true);
    return await enqueue(async () => {
      const { nodes = [], subscriptions = [] } = await storage.get(['nodes', 'subscriptions']);
      if (id && !subscriptions.some(item => item.id === id)) throw new Error('اشتراک پیدا نشد.');
      if (!id && subscriptions.length >= 100) throw new Error('حداکثر ۱۰۰ اشتراک.');
      if (subscriptions.some(item => item.id !== id && item.url === address.url)) {
        throw new Error('این لینک اشتراک قبلاً اضافه شده است.');
      }
      const { rows, summary } = syncSubscription(payload, nodes, subscriptionId);
      const subscription = {
        id: subscriptionId, url: address.url,
        label: (label ?? previous?.label ?? '').trim().slice(0, 100) || address.hostname,
        updatedAt: Date.now()
      };
      const list = id ? subscriptions.map(item => item.id === id ? subscription : item) : [...subscriptions, subscription];
      await storage.set({ nodes: rows, subscriptions: list });
      return summary;
    });
  } finally {
    syncing.delete(subscriptionId);
  }
}

async function scan(ids, speed) {
  if (testing) throw new Error('آزمون دیگری در حال اجرا است.');
  testing = true;
  try {
    await api('/status');
    const selected = new Set(ids);
    const { nodes = [] } = await storage.get('nodes');
    const targets = nodes.filter(row => selected.has(row.id) && row.node && (!speed || row.health?.ok));
    if (!targets.length) throw new Error(speed ? 'ابتدا کانفیگ سالم را با آزمون اتصال پیدا کنید.' : 'کانفیگی برای آزمون وجود ندارد.');
    const summary = { passed: 0, failed: 0, errors: 0 };
    for (let index = 0; index < targets.length; index += 4) {
      const results = await Promise.all(targets.slice(index, index + 4).map(async row => {
        try {
          const result = await api('/test', { node: row.node, speed });
          summary[result.ok ? 'passed' : 'failed']++;
          return [row.id, { ...result, at: Date.now(), input: row.raw }];
        } catch {
          summary.errors++;
          return [row.id, null];
        }
      }));
      const byId = new Map(results);
      await updateNodes(rows => ({ rows: rows.map(row => {
        const result = byId.get(row.id);
        if (!result || row.raw !== result.input) return row;
        const { input, ...measurement } = result;
        return { ...row, [speed ? 'speed' : 'health']: measurement };
      }) }));
      if (summary.errors === index + results.length) break;
    }
    return summary;
  } finally {
    testing = false;
  }
}

const actions = {
  status: current,
  connect,
  disconnect,
  import: async ({ raw }) => {
    if (typeof raw !== 'string' || raw.length > 1_500_000) throw new Error('حجم ورودی بیش از حد مجاز است.');
    return updateNodes(nodes => importNodes(raw, nodes));
  },
  feed: async ({ url }) => {
    const source = githubRaw(url);
    const payload = await fetchFeed(source);
    return updateNodes(nodes => importNodes(payload, nodes, source));
  },
  freeCandidates: fetchFreeCandidates,
  freeBatch: testFreeBatch,
  updateSubscription,
  deleteSubscription: ({ id }) => enqueue(async () => {
    const { nodes = [], subscriptions = [] } = await storage.get(['nodes', 'subscriptions']);
    await storage.set({
      nodes: nodes.map(row => detachSubscription(row, id)).filter(Boolean),
      subscriptions: subscriptions.filter(item => item.id !== id)
    });
    return {};
  }),
  editNode: ({ id, raw }) => {
    const parsed = parseNode(raw);
    return updateNodes(nodes => {
      if (!nodes.some(row => row.id === id)) throw new Error('کانفیگ پیدا نشد.');
      if (nodes.some(row => row.id !== id && JSON.stringify(row.node) === JSON.stringify(parsed.node))) {
        throw new Error('این کانفیگ قبلاً ثبت شده است.');
      }
      return { rows: nodes.map(row => row.id === id ? { id, raw, ...parsed, source: '' } : row) };
    });
  },
  deleteNodes: ({ ids = [], status }) => updateNodes(nodes => {
    const remove = new Set(ids);
    const rows = nodes.filter(row => !remove.has(row.id)
      && !(status === 'invalid' && (!row.node || row.health?.invalid))
      && !(status === 'failed' && row.node && row.health?.ok === false && !row.health.invalid));
    return { rows, summary: { removed: nodes.length - rows.length } };
  }),
  saveMaster: ({ profile }) => enqueue(async () => {
    const { masters = [] } = await storage.get('masters');
    if (!masters.some(row => row.id === profile.id) && masters.length >= 100) throw new Error('حداکثر ۱۰۰ پروفایل.');
    await storage.set({ masters: [...masters.filter(row => row.id !== profile.id), profile] });
    return {};
  }),
  deleteMaster: ({ id }) => enqueue(async () => {
    const { masters = [] } = await storage.get('masters');
    await storage.set({ masters: masters.filter(row => row.id !== id) });
    return {};
  }),
  scan: ({ ids, speed }) => scan(ids.slice(0, LIMIT), speed)
};

chrome.runtime.onMessage.addListener((message, sender, respond) => {
  const action = Object.hasOwn(actions, message?.action) && actions[message.action];
  if (!action || sender.id !== chrome.runtime.id || !sender.url?.startsWith(chrome.runtime.getURL(''))) return false;
  Promise.resolve().then(() => action(message))
    .then(result => respond({ result }), error => respond({ error: error.message }));
  return true;
});
