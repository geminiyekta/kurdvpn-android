export const LIMIT = 1500;
export const DEFAULT_FREE_COUNT = 25;
export const FREE_FEEDS = [
  'https://raw.githubusercontent.com/youfoundamin/V2rayCollector/main/mixed_iran.txt',
  'https://raw.githubusercontent.com/SoliSpirit/v2ray-configs/refs/heads/main/Protocols/vless.txt',
  'https://raw.githubusercontent.com/barry-far/V2ray-config/main/Sub1.txt'
];
const protocols = /^(vless|vmess|trojan|ss):\/\//i;
const uuid = /^[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}$/i;
const methods = new Set([
  'aes-128-gcm', 'aes-256-gcm', 'chacha20-ietf-poly1305', 'xchacha20-ietf-poly1305',
  '2022-blake3-aes-128-gcm', '2022-blake3-aes-256-gcm', '2022-blake3-chacha20-poly1305'
]);

function decode64(value) {
  const clean = value.replace(/\s/g, '').replace(/-/g, '+').replace(/_/g, '/');
  return new TextDecoder('utf-8', { fatal: true }).decode(Uint8Array.from(atob(clean), c => c.charCodeAt(0)));
}

function requireValue(condition) {
  if (!condition) throw new Error('قالب کانفیگ پشتیبانی نمی‌شود یا ناقص است.');
}

export function parseNode(raw) {
  requireValue(raw.length <= 8192 && protocols.test(raw));
  const protocol = raw.split(':')[0].toLowerCase();
  let label, address, port, secret, method, params;
  if (protocol === 'vmess') {
    const data = JSON.parse(decode64(raw.slice(8)));
    requireValue(!data.type || ['none', 'gun'].includes(data.type));
    label = data.ps;
    address = data.add;
    port = Number(data.port);
    secret = data.id;
    params = { type: data.net, security: data.tls, sni: data.sni || data.host, host: data.host,
      path: data.path, serviceName: data.path, fp: data.fp, alpn: data.alpn, pbk: data.pbk, sid: data.sid,
      spx: data.spx, alterId: Number(data.aid || 0), cipher: data.scy };
  } else {
    let source = raw;
    if (protocol === 'ss') {
      const [encoded, fragment] = raw.slice(5).split('#', 2);
      if (!encoded.includes('@')) {
        const payload = decode64(encoded);
        const separator = payload.lastIndexOf('@');
        requireValue(separator > 0);
        const credentials = btoa(String.fromCharCode(...new TextEncoder().encode(payload.slice(0, separator))));
        source = 'ss://' + encodeURIComponent(credentials) + payload.slice(separator) + (fragment ? '#' + fragment : '');
      }
    }
    const url = new URL(source);
    requireValue(!url.searchParams.has('plugin') && !url.searchParams.has('extra')
      && (!url.searchParams.get('headerType') || url.searchParams.get('headerType') === 'none'));
    label = decodeURIComponent(url.hash.slice(1));
    address = url.hostname.replace(/^\[|\]$/g, '');
    port = Number(url.port) || (protocol === 'trojan' && !url.port ? 443 : 0);
    secret = decodeURIComponent(url.username);
    if (protocol === 'trojan' && url.password) secret += ':' + decodeURIComponent(url.password);
    params = Object.fromEntries(url.searchParams);
    if (protocol === 'ss') {
      const credentials = url.password ? secret + ':' + decodeURIComponent(url.password) : decode64(secret);
      const separator = credentials.indexOf(':');
      requireValue(separator > 0);
      method = credentials.slice(0, separator);
      secret = credentials.slice(separator + 1);
    }
  }
  requireValue(typeof address === 'string' && /^[a-z0-9.:-]{1,253}$/i.test(address)
    && Number.isInteger(port) && port > 0 && port <= 65535 && typeof secret === 'string' && secret.length > 0);
  requireValue(!['vless', 'vmess'].includes(protocol) || uuid.test(secret));
  requireValue(protocol !== 'ss' || methods.has(method));
  requireValue(protocol !== 'vless' || !params.encryption || params.encryption === 'none');
  requireValue(protocol !== 'vmess' || (params.alterId === 0 && (!params.cipher ||
    ['auto', 'aes-128-gcm', 'chacha20-poly1305', 'none', 'zero'].includes(params.cipher))));
  const transport = { raw: 'tcp', splithttp: 'xhttp' }[params.type] || params.type || 'tcp';
  const security = params.security || (protocol === 'trojan' ? 'tls' : 'none');
  requireValue(['tcp', 'ws', 'grpc', 'httpupgrade', 'xhttp'].includes(transport)
    && ['none', 'tls', 'reality'].includes(security)
    && (security !== 'reality' || (params.pbk && params.sni)));
  requireValue(!params.flow || params.flow === 'xtls-rprx-vision');
  const node = { protocol, address: address.toLowerCase(), port, secret, transport, security };
  const details = {
    method, flow: params.flow, sni: params.sni, fp: params.fp, pbk: params.pbk, sid: params.sid,
    spx: params.spx, alpn: params.alpn, host: params.host, path: params.path, mode: params.mode,
    serviceName: params.serviceName, alterId: params.alterId, cipher: params.cipher
  };
  for (const [key, value] of Object.entries(details)) {
    if (typeof value === 'string' && value) node[key] = value;
    if (key === 'alterId' && Number.isInteger(value) && value >= 0) node[key] = value;
  }
  return { label: String(label || address).slice(0, 100), node };
}

function encode64(value) {
  const bytes = new TextEncoder().encode(value);
  return btoa(Array.from(bytes, byte => String.fromCharCode(byte)).join(''));
}

function* xrayLinks(config) {
  if (!Array.isArray(config?.outbounds)) return;
  for (const outbound of config.outbounds) {
    const protocol = outbound?.protocol === 'shadowsocks' ? 'ss' : outbound?.protocol;
    if (!['vless', 'vmess', 'trojan', 'ss'].includes(protocol) || outbound.proxySettings
        || outbound.streamSettings?.sockopt?.dialerProxy) continue;
    const stream = outbound.streamSettings || {};
    const type = stream.network || 'tcp';
    const security = stream.security || 'none';
    const transport = stream[type + 'Settings'] || stream.rawSettings || stream.tcpSettings || {};
    if (!['none', undefined].includes(transport.header?.type) || transport.extra) continue;
    const secure = security === 'reality' ? stream.realitySettings : stream.tlsSettings;
    const host = transport.host || transport.headers?.Host;
    const settings = outbound.settings;
    const servers = settings?.vnext || settings?.servers || (settings?.address ? [settings] : []);
    if (!Array.isArray(servers)) continue;
    for (const server of servers) {
      if (typeof server?.address !== 'string' || !/^[a-z0-9.:-]{1,253}$/i.test(server.address) ||
          !Number.isInteger(server.port)) continue;
      const users = server.users ?? [server];
      if (!Array.isArray(users)) continue;
      for (const user of users) {
        const label = config.remarks || outbound.tag || server.address;
        const secret = user?.id || user?.password;
        if (typeof secret !== 'string' || !secret || secret.length > 4096) continue;
        if (protocol === 'vmess') {
          yield 'vmess://' + encode64(JSON.stringify({
            ps: label, add: server.address, port: server.port, id: secret, aid: user.alterId, scy: user.security,
            net: type, tls: security, sni: secure?.serverName, host, path: transport.serviceName || transport.path,
            fp: secure?.fingerprint, alpn: Array.isArray(secure?.alpn) ? secure.alpn.join(',') : secure?.alpn,
            pbk: secure?.password || secure?.publicKey, sid: secure?.shortId, spx: secure?.spiderX
          }));
          continue;
        }
        const password = protocol === 'ss' ? encode64(user.method + ':' + secret) : secret;
        const address = server.address.includes(':') ? '[' + server.address + ']' : server.address;
        const query = new URLSearchParams();
        const properties = {
          type, security, host, path: transport.path, mode: transport.mode, serviceName: transport.serviceName,
          sni: secure?.serverName, fp: secure?.fingerprint, alpn: secure?.alpn,
          pbk: secure?.password || secure?.publicKey, sid: secure?.shortId, spx: secure?.spiderX,
          flow: user.flow, encryption: user.encryption
        };
        for (const [key, value] of Object.entries(properties)) {
          if (typeof value === 'string' && value) query.set(key, value);
          if (key === 'alpn' && Array.isArray(value)) query.set(key, value.join(','));
        }
        yield protocol + '://' + encodeURIComponent(password) + '@' + address + ':' + server.port + '?' + query +
          '#' + encodeURIComponent(String(label).slice(0, 100));
      }
    }
  }
}

function* feedLines(payload) {
  if (/^[{["]/.test(payload)) {
    let data;
    try { data = JSON.parse(payload); } catch { /* Treat invalid JSON as text. */ }
    if (typeof data === 'string') {
      yield* data.split(/\r?\n/);
      return;
    }
    if (data && typeof data === 'object') {
      const configs = Array.isArray(data) ? data : Array.isArray(data.configs) ? data.configs : [data];
      for (const config of configs) {
        if (typeof config === 'string') yield* config.split(/\r?\n/);
        else yield* xrayLinks(config);
      }
      return;
    }
  }
  yield* payload.split(/\r\n|\n|\r/);
}

export function* readFeed(input) {
  let payload = input.trim();
  if (payload && /^[a-zA-Z0-9+/_=\s-]+$/.test(payload)) {
    try { payload = decode64(payload); } catch { /* Treat malformed base64 as an invalid row. */ }
  }
  for (const line of feedLines(payload.trim())) {
    const raw = line.trim();
    if (!raw || raw.startsWith('#')) continue;
    let parsed;
    try { parsed = parseNode(raw); } catch { /* Keep invalid rows available for bulk removal. */ }
    yield { raw: raw.slice(0, 8192), label: parsed?.label || 'کانفیگ نامعتبر', node: parsed?.node ?? null };
  }
}

export function nodeKey(row) {
  return row.node ? JSON.stringify(row.node) : row.raw;
}

export function pickFreeCandidates(feeds, existing, budget) {
  const known = new Set(existing.map(nodeKey));
  const iterators = feeds.map(({ source, payload }) => ({ source, reader: readFeed(payload) }));
  const candidates = [];
  while (iterators.length && candidates.length < budget) {
    for (let index = 0; index < iterators.length && candidates.length < budget;) {
      const { source, reader } = iterators[index];
      let next = reader.next();
      while (!next.done && (!next.value.node || known.has(nodeKey(next.value)))) next = reader.next();
      if (next.done) {
        iterators.splice(index, 1);
        continue;
      }
      known.add(nodeKey(next.value));
      candidates.push({ raw: next.value.raw, source });
      index++;
    }
  }
  return candidates;
}

export function importNodes(input, existing, source = '', { count = LIMIT, validOnly = false } = {}) {
  const known = new Map(existing.map((row, index) => [nodeKey(row), index]));
  const rows = [...existing];
  const summary = { added: 0, invalid: 0, duplicates: 0, truncated: false };
  for (const candidate of readFeed(input)) {
    if (summary.added >= count && count < LIMIT) break;
    if (!candidate.node && validOnly) {
      summary.invalid++;
      continue;
    }
    const key = nodeKey(candidate);
    if (known.has(key)) {
      summary.duplicates++;
      const index = known.get(key);
      if (!validOnly && rows[index].subscriptionOnly) {
        rows[index] = { ...rows[index], source, subscriptionOnly: false };
      }
      continue;
    }
    if (rows.length >= LIMIT) { summary.truncated = true; break; }
    known.set(key, rows.length);
    rows.push({ id: crypto.randomUUID(), ...candidate, source });
    summary.added++;
    if (!candidate.node) summary.invalid++;
  }
  return { rows, summary };
}

export function githubRaw(value) {
  const url = new URL(value.trim());
  requireValue(url.protocol === 'https:' && !url.username && !url.password && !url.port && !url.search);
  const parts = url.pathname.split('/').slice(1);
  if (url.hostname === 'github.com' && parts[2] === 'blob' && parts.length >= 5) parts.splice(2, 1);
  else requireValue(url.hostname === 'raw.githubusercontent.com' && parts.length >= 4);
  requireValue(parts.every(part => part && part !== '.' && part !== '..' && !/%(?:2f|5c)/i.test(part)));
  return 'https://raw.githubusercontent.com/' + parts.join('/');
}

export function subscriptionAddress(value) {
  let url;
  try { url = new URL(value.trim()); } catch { /* Report a generic error without the subscription link. */ }
  if (!url || url.href.length > 4096 || url.protocol !== 'https:' || url.username || url.password) {
    throw new Error('لینک مستقیم HTTPS اشتراک را وارد کنید.');
  }
  if (url.hostname === 'github.com' && url.pathname.split('/')[3] === 'blob') {
    url = new URL(githubRaw(url.href));
  }
  url.hash = '';
  return { url: url.href, origin: 'https://' + url.hostname + '/*', hostname: url.hostname };
}

export function detachSubscription(row, id) {
  const ids = row.subscriptionIds;
  if (!ids?.includes(id)) return row;
  const subscriptionIds = ids.filter(value => value !== id);
  return subscriptionIds.length || !row.subscriptionOnly ? { ...row, subscriptionIds } : null;
}

export function syncSubscription(input, existing, id) {
  const incoming = new Map();
  for (const row of readFeed(input)) {
    if (!row.node) continue;
    const key = nodeKey(row);
    if (!incoming.has(key)) incoming.set(key, row);
  }
  if (!incoming.size) {
    if (/^\s*</.test(input)) throw new Error('سرور اشتراک به‌جای کانفیگ یک صفحهٔ وب برگرداند.');
    throw new Error('اشتراک کانفیگ قابل استفادهٔ VLESS، VMess، Trojan یا Shadowsocks برنگرداند.');
  }

  const rows = [];
  const summary = { added: 0, removed: 0, total: 0, truncated: false };
  for (const row of existing) {
    const key = nodeKey(row);
    const candidate = incoming.get(key);
    if (candidate) {
      incoming.delete(key);
      const ids = row.subscriptionIds || [];
      if (row.subscriptionOnly && ids.length === 1 && ids[0] === id) {
        rows.push({ ...row, ...candidate });
      } else {
        rows.push(ids.includes(id) ? row : { ...row, subscriptionIds: [...ids, id] });
      }
      summary.total++;
    } else {
      const remaining = detachSubscription(row, id);
      if (remaining) rows.push(remaining);
      if (remaining !== row) summary.removed++;
    }
  }
  for (const row of incoming.values()) {
    if (rows.length >= LIMIT) { summary.truncated = true; break; }
    rows.push({ id: crypto.randomUUID(), ...row, subscriptionIds: [id], subscriptionOnly: true });
    summary.added++;
    summary.total++;
  }
  return { rows, summary };
}

export function bestNodes(rows) {
  return rows.filter(row => row.node && row.health?.ok)
    .sort((a, b) => a.health.ms - b.health.ms);
}
