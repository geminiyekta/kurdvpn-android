import { dateTime, initLanguage, t, translatedError } from './i18n.mjs';
import { $, button, number, send } from './ui.mjs';
import { DEFAULT_FREE_COUNT, LIMIT, subscriptionAddress } from './profiles.mjs';

const pageSize = 25;
const checked = new Set();
let nodes = [], masters = [], subscriptions = [], filter = 'all', page = 0, pageRows = [];
let editingNode, editingMaster, scanJob, noticeTimer;
let editingSubscription, freeJob;
const pendingSubscriptions = new Set();

function notify(message, error = false) {
  clearTimeout(noticeTimer);
  $('notice').textContent = message;
  $('notice').className = error ? 'error' : '';
  $('notice').hidden = false;
  noticeTimer = setTimeout(() => { $('notice').hidden = true; }, 5000);
}

function classify(row) {
  if (!row.node || row.health?.invalid) return 'invalid';
  if (!row.health) return 'untested';
  return row.health.ok ? 'good' : 'failed';
}

function visibleRows() {
  const search = $('search').value.trim().toLowerCase();
  return nodes.filter(row => (filter === 'all' || classify(row) === filter) &&
    [row.label, row.node?.address].some(value => value?.toLowerCase().includes(search)))
    .sort((a, b) => (a.health?.ms ?? Infinity) - (b.health?.ms ?? Infinity));
}

function cell(text = '') {
  const td = document.createElement('td');
  td.textContent = text;
  return td;
}

function renderNodes() {
  const counts = { good: 0, failed: 0, invalid: 0, untested: 0 };
  for (const row of nodes) counts[classify(row)]++;
  $('count-all').textContent = number.format(nodes.length);
  for (const key of ['good', 'failed', 'invalid']) $('count-' + key).textContent = number.format(counts[key]);
  const visible = visibleRows();
  const pages = Math.ceil(visible.length / pageSize);
  page = Math.max(0, Math.min(page, pages - 1));
  pageRows = visible.slice(page * pageSize, (page + 1) * pageSize);
  const table = pageRows.map(row => {
    const displayName = row.node ? row.label : t('invalidConfig');
    const tr = document.createElement('tr');
    const select = cell();
    const checkbox = document.createElement('input');
    checkbox.type = 'checkbox';
    checkbox.setAttribute('aria-label', t('selectRow', { name: displayName }));
    checkbox.checked = checked.has(row.id);
    checkbox.addEventListener('change', () => {
      if (checkbox.checked) checked.add(row.id);
      else checked.delete(row.id);
      renderActions();
    });
    select.append(checkbox);
    const label = cell();
    const title = document.createElement('bdi');
    const meta = document.createElement('small');
    title.textContent = displayName;
    const source = row.source ? 'GitHub' : subscriptions.find(item => row.subscriptionIds?.includes(item.id))?.label;
    meta.textContent = row.node ? [row.node.protocol.toUpperCase(), row.node.address, source].filter(Boolean).join(' · ') : '—';
    label.append(title, meta);
    const status = cell();
    const badge = document.createElement('span');
    const state = classify(row);
    badge.className = 'badge ' + state;
    badge.textContent = t(state);
    if (row.health?.error) badge.title = translatedError(row.health.error);
    status.append(badge);
    const latency = cell(state === 'good' ? number.format(row.health.ms) + ' ms' : '—');
    latency.dir = 'ltr';
    const speed = cell(row.speed?.ok ? number.format(row.speed.mbps) + ' Mbps' : '—');
    speed.dir = 'ltr';
    if (row.speed?.error) speed.title = translatedError(row.speed.error);
    const actions = cell();
    actions.className = 'row-actions';
    actions.append(button(t('edit'), () => openNode(row)), button(t('delete'), () => removeNodes([row.id]), 'subtle danger'));
    tr.append(select, label, status, latency, speed, actions);
    return tr;
  });
  $('rows').replaceChildren(...table);
  $('empty-nodes').hidden = Boolean(visible.length);
  $('empty-nodes').textContent = nodes.length ? t('noMatching') : t('emptyNodes');
  $('pager').hidden = pages <= 1;
  $('page').textContent = number.format(page + 1) + ' / ' + number.format(pages);
  $('previous').disabled = page === 0;
  $('next').disabled = page + 1 >= pages;
  $('purge').disabled = !counts.invalid;
  renderActions(visible);
}

function renderActions(visible = visibleRows()) {
  const targets = checked.size ? nodes.filter(row => checked.has(row.id)) : visible;
  $('scan').disabled = Boolean(freeJob) || scanJob?.speed === true || (!scanJob && !targets.some(row => classify(row) !== 'invalid'));
  $('speed').disabled = Boolean(freeJob) || scanJob?.speed === false || (!scanJob && !targets.some(row => classify(row) === 'good'));
  $('free-feed').querySelector('button').disabled = Boolean(scanJob);
  $('delete-selected').hidden = !checked.size;
  const selected = pageRows.filter(row => checked.has(row.id)).length;
  $('select-page').checked = Boolean(pageRows.length && selected === pageRows.length);
  $('select-page').indeterminate = selected > 0 && selected < pageRows.length;
  $('select-page').disabled = !pageRows.length;
}

$('select-page').addEventListener('change', event => {
  for (const row of pageRows) {
    if (event.target.checked) checked.add(row.id);
    else checked.delete(row.id);
  }
  renderNodes();
});

for (const item of document.querySelectorAll('[data-filter]')) {
  item.addEventListener('click', () => {
    for (const other of document.querySelectorAll('[data-filter]')) other.setAttribute('aria-pressed', other === item);
    filter = item.dataset.filter;
    page = 0;
    renderNodes();
  });
}
$('search').addEventListener('input', () => { page = 0; renderNodes(); });
$('previous').addEventListener('click', () => { page--; renderNodes(); });
$('next').addEventListener('click', () => { page++; renderNodes(); });

async function removeNodes(ids, status) {
  try {
    const { removed } = await send('deleteNodes', { ids, status });
    ids.forEach(id => checked.delete(id));
    notify(t('deletedCount', { count: number.format(removed) }));
  } catch (error) {
    notify(translatedError(error.message), true);
  }
}
$('delete-selected').addEventListener('click', () => {
  if (confirm(t('confirmSelected'))) removeNodes([...checked]);
});
$('purge').addEventListener('click', () => {
  if (confirm(t('confirmInvalid'))) removeNodes([], 'invalid');
});

async function scan(speed) {
  if (scanJob) {
    scanJob.cancelled = true;
    $('scan-progress').textContent = t('finishingTests');
    return;
  }
  const available = checked.size ? nodes.filter(row => checked.has(row.id)) : visibleRows();
  const ids = available.filter(row => speed ? classify(row) === 'good' : classify(row) !== 'invalid').map(row => row.id);
  scanJob = { speed, cancelled: false };
  const totals = { passed: 0, failed: 0, errors: 0 };
  const action = $(speed ? 'speed' : 'scan');
  const label = action.textContent;
  action.textContent = t('stopTest');
  renderActions(available);
  try {
    for (let index = 0; index < ids.length && !scanJob.cancelled; index += 8) {
      $('scan-progress').textContent = t('testProgress', { done: number.format(Math.min(index + 8, ids.length)), total: number.format(ids.length) });
      const summary = await send('scan', { ids: ids.slice(index, index + 8), speed });
      for (const key of Object.keys(totals)) totals[key] += summary[key];
      if (!summary.passed && !summary.failed && summary.errors) throw new Error(t('testNoReply'));
    }
    $('scan-progress').textContent = [
      t('passedCount', { count: number.format(totals.passed) }), t('failedCount', { count: number.format(totals.failed) }),
      totals.errors && t('errorCount', { count: number.format(totals.errors) })
    ].filter(Boolean).join(' · ');
  } catch (error) {
    $('scan-progress').textContent = '';
    notify(translatedError(error.message), true);
  } finally {
    action.textContent = label;
    scanJob = null;
    renderActions();
  }
}
$('scan').addEventListener('click', () => scan(false));
$('speed').addEventListener('click', () => scan(true));

function openNode(row) {
  editingNode = row?.id;
  $('node-title').textContent = row ? t('editConfig') : t('addConfig');
  $('raw-node').value = row?.raw || '';
  $('github-url').value = '';
  $('node-error').textContent = $('feed-error').textContent = '';
  $('feed-form').hidden = Boolean(row);
  $('node-dialog').showModal();
}
$('add-node').addEventListener('click', () => openNode());

function submission(id, errorId, callback) {
  $(id).addEventListener('submit', async event => {
    event.preventDefault();
    const submit = event.submitter;
    if (submit) submit.disabled = true;
    $(errorId).textContent = '';
    try { await callback(); }
    catch (error) { $(errorId).textContent = translatedError(error.message); }
    finally { if (submit) submit.disabled = false; }
  });
}

function imported(summary) {
  $('node-dialog').close();
  notify([
    t('addedCount', { count: number.format(summary.added) }),
    summary.invalid && t('invalidCount', { count: number.format(summary.invalid) }),
    summary.duplicates && t('duplicateCount', { count: number.format(summary.duplicates) }),
    summary.truncated && t('listFull')
  ].filter(Boolean).join(' · '));
}

submission('node-form', 'node-error', async () => {
  const raw = $('raw-node').value.trim();
  if (!raw) throw new Error(t('enterConfig'));
  if (editingNode) {
    await send('editNode', { id: editingNode, raw });
    $('node-dialog').close();
    notify(t('configSaved'));
  } else imported(await send('import', { raw }));
});
submission('feed-form', 'feed-error', async () => imported(await send('feed', { url: $('github-url').value })));

$('free-count').max = LIMIT;
$('free-feed').addEventListener('submit', async event => {
  event.preventDefault();
  if (freeJob) {
    freeJob.cancelled = true;
    $('free-result').textContent = t('finishingTests');
    return;
  }
  const count = $('free-count').valueAsNumber;
  const submit = event.submitter;
  const label = submit.textContent;
  freeJob = { cancelled: false };
  $('free-count').readOnly = true;
  submit.textContent = t('stopFetch');
  $('free-result').textContent = t('fetchingGitHub');
  renderActions();
  let added = 0, tested = 0, truncated = false;
  try {
    await chrome.storage.local.set({ freeCount: count });
    const { candidates } = await send('freeCandidates', { count });
    while (!freeJob.cancelled && tested < candidates.length && added < count && !truncated) {
      const batch = candidates.slice(tested, tested + Math.min(4, count - added));
      $('free-result').textContent = t('freeProgress', { tested: number.format(tested), added: number.format(added) });
      const summary = await send('freeBatch', { candidates: batch });
      tested += batch.length;
      added += summary.added;
      truncated = summary.truncated;
    }
    $('free-result').textContent = [
      freeJob.cancelled && t('testStopped'),
      added ? t('workingAdded', { count: number.format(added) })
        : !freeJob.cancelled && (tested ? t('noWorking') : t('noNew')),
      tested && t('testsCount', { count: number.format(tested) }),
      truncated && t('listFull')
    ].filter(Boolean).join(' · ');
  } catch (error) {
    $('free-result').textContent = '';
    notify(translatedError(error.message), true);
  } finally {
    submit.textContent = label;
    $('free-count').readOnly = false;
    freeJob = undefined;
    renderActions();
  }
});

function openSubscription(subscription) {
  editingSubscription = subscription?.id;
  $('subscription-title').textContent = subscription ? t('editSub') : t('addSub');
  $('save-subscription').textContent = subscription ? t('saveAndRefresh') : t('addConfigs');
  $('subscription-name').value = subscription?.label || '';
  $('subscription-url').value = subscription?.url || '';
  $('subscription-error').textContent = '';
  $('subscription-dialog').showModal();
}
$('add-subscription').addEventListener('click', () => openSubscription());

async function updateSubscription(args, permissionUrl = args.url) {
  const address = subscriptionAddress(permissionUrl);
  if (!await chrome.permissions.request({ origins: [address.origin] })) {
    throw new Error(t('subPermission'));
  }
  const summary = await send('updateSubscription', args);
  notify([
    t('subTotal', { count: number.format(summary.total) }),
    summary.added && t('subNew', { count: number.format(summary.added) }),
    summary.removed && t('subRemoved', { count: number.format(summary.removed) }),
    summary.truncated && t('listFull')
  ].filter(Boolean).join(' · '));
}

submission('subscription-form', 'subscription-error', async () => {
  const profile = { id: editingSubscription, url: $('subscription-url').value, label: $('subscription-name').value };
  await updateSubscription(profile);
  $('subscription-dialog').close();
});

async function refreshSubscription(subscription) {
  pendingSubscriptions.add(subscription.id);
  try {
    const pending = updateSubscription({ id: subscription.id }, subscription.url);
    renderSubscriptions();
    await pending;
  } catch (error) {
    notify(translatedError(error.message), true);
  } finally {
    pendingSubscriptions.delete(subscription.id);
    renderSubscriptions();
  }
}

function renderSubscriptions() {
  const counts = new Map();
  for (const row of nodes) {
    for (const id of row.subscriptionIds || []) counts.set(id, (counts.get(id) || 0) + 1);
  }
  const rows = subscriptions.map(subscription => {
    const row = document.createElement('div');
    row.className = 'master-row';
    const description = document.createElement('div');
    const name = document.createElement('bdi');
    name.textContent = subscription.label;
    const details = document.createElement('small');
    details.textContent = [
      new URL(subscription.url).hostname,
      t('configsCount', { count: number.format(counts.get(subscription.id) || 0) }),
      dateTime.format(subscription.updatedAt)
    ].join(' · ');
    description.append(name, details);
    const actions = document.createElement('div');
    actions.className = 'subscription-actions';
    const busy = pendingSubscriptions.has(subscription.id);
    const refresh = button(busy ? t('fetching') : t('refresh'), () => refreshSubscription(subscription), '');
    const edit = button(t('edit'), () => openSubscription(subscription));
    const remove = button(t('delete'), async () => {
      if (!confirm(t('confirmSub'))) return;
      try { await send('deleteSubscription', { id: subscription.id }); }
      catch (error) { notify(translatedError(error.message), true); }
    }, 'subtle danger');
    for (const action of [refresh, edit, remove]) action.disabled = busy;
    actions.append(refresh, edit, remove);
    row.append(description, actions);
    return row;
  });
  if (!rows.length) {
    const empty = document.createElement('p');
    empty.className = 'empty';
    empty.textContent = t('emptySubs');
    rows.push(empty);
  }
  $('subscription-list').replaceChildren(...rows);
}

function renderMasters() {
  const rows = masters.map(profile => {
    const row = document.createElement('div');
    row.className = 'master-row';
    const description = document.createElement('div');
    const label = document.createElement('bdi');
    label.textContent = profile.label;
    const details = document.createElement('small');
    details.textContent = profile.domains.join(', ') + ' · ' + t('resolverCount', { count: number.format(profile.resolvers.length) });
    description.append(label, details);
    const actions = document.createElement('div');
    actions.className = 'row-actions';
    actions.append(button(t('edit'), () => openMaster(profile)), button(t('delete'), async () => {
      if (!confirm(t('confirmMaster'))) return;
      try { await send('deleteMaster', { id: profile.id }); }
      catch (error) { notify(translatedError(error.message), true); }
    }, 'subtle danger'));
    row.append(description, actions);
    return row;
  });
  if (!rows.length) {
    const empty = document.createElement('p');
    empty.className = 'empty';
    empty.textContent = t('emptyMaster');
    rows.push(empty);
  }
  $('master-list').replaceChildren(...rows);
}

function openMaster(profile) {
  editingMaster = profile?.id;
  $('master-title').textContent = profile ? t('editMaster') : t('masterProfile');
  $('master-name').value = profile?.label || '';
  $('master-domains').value = profile?.domains.join(', ') || '';
  $('master-encryption').value = profile?.encryption ?? 1;
  $('master-key').value = profile?.key || '';
  $('master-resolvers').value = profile?.resolvers.join('\n') || '';
  $('master-error').textContent = '';
  $('master-dialog').showModal();
}
$('add-master').addEventListener('click', () => openMaster());
submission('master-form', 'master-error', async () => {
  const profile = {
    id: editingMaster || crypto.randomUUID(),
    label: $('master-name').value.trim(),
    domains: $('master-domains').value.trim().split(/[\s,،]+/).filter(Boolean),
    encryption: Number($('master-encryption').value),
    key: $('master-key').value.trim(),
    resolvers: [...new Set($('master-resolvers').value.split(/\r?\n/).map(line => line.trim())
      .filter(line => line && !line.startsWith('#')))]
  };
  if (!profile.label || !profile.domains.length || profile.domains.length > 8 || !profile.resolvers.length
      || profile.resolvers.length > 128 || (profile.encryption && !profile.key)) {
    throw new Error(t('checkMaster'));
  }
  await send('saveMaster', { profile });
  $('master-dialog').close();
  notify(t('profileSaved'));
});
for (const close of document.querySelectorAll('.close')) {
  close.addEventListener('click', () => {
    const dialog = close.closest('dialog');
    if (dialog.id !== 'subscription-dialog' || !$('save-subscription').disabled) dialog.close();
  });
}
$('subscription-dialog').addEventListener('cancel', event => {
  if ($('save-subscription').disabled) event.preventDefault();
});

async function bridgeStatus() {
  const status = await send('status').catch(() => ({}));
  $('bridge-dot').className = 'dot' + (status.bridge ? ' good' : '');
  $('bridge-state').textContent = status.bridge ? t('coreReady') : t('coreMissing');
}
for (const nav of document.querySelectorAll('[data-section]')) {
  nav.addEventListener('click', () => {
    for (const item of document.querySelectorAll('[data-section]')) {
      if (item === nav) item.setAttribute('aria-current', 'page');
      else item.removeAttribute('aria-current');
      $(item.dataset.section).hidden = item !== nav;
    }
  });
}
chrome.storage.onChanged.addListener((changes, area) => {
  if (area !== 'local') return;
  if (changes.nodes) {
    nodes = changes.nodes.newValue || [];
    const ids = new Set(nodes.map(row => row.id));
    for (const id of checked) if (!ids.has(id)) checked.delete(id);
  }
  if (changes.subscriptions) subscriptions = changes.subscriptions.newValue || [];
  if (changes.nodes || changes.subscriptions) {
    renderNodes();
    renderSubscriptions();
  }
  if (changes.masters) {
    masters = changes.masters.newValue || [];
    renderMasters();
  }
});
initLanguage();
const saved = await chrome.storage.local.get(['nodes', 'masters', 'subscriptions', 'freeCount']);
nodes = saved.nodes || [];
masters = saved.masters || [];
subscriptions = saved.subscriptions || [];
$('free-count').value = saved.freeCount ?? DEFAULT_FREE_COUNT;
renderNodes();
renderMasters();
renderSubscriptions();
bridgeStatus();
