import { t } from './i18n.mjs';
import {
  bestNodes, detachSubscription, FREE_FEEDS, githubRaw, importNodes, LIMIT, nodeKey,
  parseNode, pickFreeCandidates, subscriptionAddress, syncSubscription
} from './profiles.mjs';

const storage = chrome.storage.local;
let mutations = Promise.resolve();
let testing = false;
let switching;
const syncing = new Set();

async function api(path, payload = {}) {
  return KurdNative.control(path, payload);
}

async function current() {
  const { route, pendingMode, pendingEngine, pendingAttempt } = await api('/status');
  return {
    state: route ? route.alive ? 'connected' : 'interrupted' : 'idle',
    active: route, pendingMode, pendingEngine, pendingAttempt
  };
}

async function setEngines({ v2ray, master, attemptId, engine }) {
  if (typeof v2ray !== 'boolean' || typeof master !== 'boolean') throw new Error(t('invalidRoute'));
  if (switching) throw new Error(t('busyRoute'));
  const attempt = { id: attemptId, cancelled: false };
  switching = attempt;
  try {
    if (!v2ray && !master) {
      await api('/disconnect');
      return current();
    }
    const { route } = await api('/status');
    const keepV2ray = v2ray && ['v2ray', 'chain'].includes(route?.mode);
    const keepMaster = master && ['master', 'chain'].includes(route?.mode);
    const { nodes = [], masters = [], selection = {} } = await storage.get(['nodes', 'masters', 'selection']);
    const mode = v2ray && master ? 'chain' : v2ray ? 'v2ray' : 'master';
    const profile = master && !keepMaster ? masters.find(item => item.id === selection.master) : undefined;
    const candidates = !v2ray || keepV2ray ? [null] : selection.node === 'best'
      ? bestNodes(nodes).slice(0, master ? 1 : 3)
      : nodes.filter(item => item.id === selection.node && item.node);
    if (master && !keepMaster && !profile) throw new Error(t('masterRequired'));
    if (!candidates.length) throw new Error(t('nodeRequired'));
    let lastError;
    for (const candidate of candidates) {
      if (attempt.cancelled) throw new Error('@connectCancelled');
      try {
        await api('/connect', { mode, keepV2ray, keepMaster, node: candidate?.node, profile,
          nodeLabel: candidate?.label, masterLabel: profile?.label, attemptId, engine });
        return current();
      } catch (error) {
        if (attempt.cancelled || ['@vpnDenied', '@connectCancelled'].includes(error.message)) throw error;
        lastError = error;
      }
    }
    throw lastError;
  } finally {
    if (switching === attempt) switching = undefined;
  }
}

async function cancelEngine({ attemptId }) {
  const attempt = switching?.id === attemptId ? switching : undefined;
  if (attempt) attempt.cancelled = true;
  await api('/cancel', { attemptId });
  if (switching === attempt) switching = undefined;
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
  if (!Number.isInteger(count) || count < 1 || count > LIMIT) throw new Error(t('invalidCountInput'));
  await api('/status');
  const fetched = await Promise.allSettled(FREE_FEEDS.map(async source => ({
    source, payload: await fetchFeed(source)
  })));
  const feeds = fetched.filter(item => item.status === 'fulfilled').map(item => item.value);
  if (!feeds.length) throw new Error(t('githubUnavailable'));
  const { nodes = [] } = await storage.get('nodes');
  const budget = Math.min(LIMIT, Math.max(32, count * 4));
  return { candidates: pickFreeCandidates(feeds, nodes, budget) };
}

async function testFreeBatch({ candidates }) {
  if (testing) throw new Error(t('busyTest'));
  if (!Array.isArray(candidates) || candidates.length < 1 || candidates.length > 4) {
    throw new Error(t('invalidTestList'));
  }
  testing = true;
  try {
    const jobs = candidates.map(({ raw, source }) => {
      if (!FREE_FEEDS.includes(source)) throw new Error(t('invalidSource'));
      return { raw, source, ...parseNode(raw) };
    });
    const results = await Promise.allSettled(jobs.map(async row => ({
      ...row, health: { ...await api('/test', { node: row.node, fallback: true, quick: true }), at: Date.now() }
    })));
    if (results.every(item => item.status === 'rejected')) {
      throw new Error(t('freeNoReply'));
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
  if (syncing.has(subscriptionId)) throw new Error(t('subBusy'));
  syncing.add(subscriptionId);
  try {
    const saved = await storage.get('subscriptions');
    const previous = saved.subscriptions?.find(item => item.id === id);
    if (id && !previous) throw new Error(t('subMissing'));
    const address = subscriptionAddress(url ?? previous?.url);
    if (!await chrome.permissions.contains({ origins: [address.origin] })) {
      throw new Error(t('subPermission'));
    }
    const payload = await fetchFeed(address.url, true);
    return await enqueue(async () => {
      const { nodes = [], subscriptions = [] } = await storage.get(['nodes', 'subscriptions']);
      if (id && !subscriptions.some(item => item.id === id)) throw new Error(t('subMissing'));
      if (!id && subscriptions.length >= 100) throw new Error(t('subLimit'));
      if (subscriptions.some(item => item.id !== id && item.url === address.url)) {
        throw new Error(t('subDuplicate'));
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
  if (testing) throw new Error(t('busyTest'));
  testing = true;
  try {
    await api('/status');
    const selected = new Set(ids);
    const { nodes = [] } = await storage.get('nodes');
    const targets = nodes.filter(row => selected.has(row.id) && row.node && (!speed || row.health?.ok));
    if (!targets.length) throw new Error(speed ? t('testFirst') : t('noTestConfigs'));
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
  setEngines,
  cancelEngine,
  import: async ({ raw }) => {
    if (typeof raw !== 'string' || raw.length > 1_500_000) throw new Error(t('inputTooLarge'));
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
      if (!nodes.some(row => row.id === id)) throw new Error(t('nodeMissing'));
      if (nodes.some(row => row.id !== id && JSON.stringify(row.node) === JSON.stringify(parsed.node))) {
        throw new Error(t('nodeDuplicate'));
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
    if (!masters.some(row => row.id === profile.id) && masters.length >= 100) throw new Error(t('masterLimit'));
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
