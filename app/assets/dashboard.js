import { $, button, number, send } from './ui.mjs';
import { DEFAULT_FREE_COUNT, LIMIT, subscriptionAddress } from './profiles.mjs';

const labels = { good: 'سالم', failed: 'ناموفق', invalid: 'نامعتبر', untested: 'آزموده‌نشده' };
const pageSize = 25;
const checked = new Set();
let nodes = [], masters = [], subscriptions = [], filter = 'all', page = 0, pageRows = [];
let editingNode, editingMaster, scanJob, noticeTimer;
let editingSubscription, freeJob;
const pendingSubscriptions = new Set();
const dateTime = new Intl.DateTimeFormat('fa-IR', { dateStyle: 'short', timeStyle: 'short' });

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
    const tr = document.createElement('tr');
    const select = cell();
    const checkbox = document.createElement('input');
    checkbox.type = 'checkbox';
    checkbox.setAttribute('aria-label', 'انتخاب ' + row.label);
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
    title.textContent = row.label;
    const source = row.source ? 'GitHub' : subscriptions.find(item => row.subscriptionIds?.includes(item.id))?.label;
    meta.textContent = row.node ? [row.node.protocol.toUpperCase(), row.node.address, source].filter(Boolean).join(' · ') : '—';
    label.append(title, meta);
    const status = cell();
    const badge = document.createElement('span');
    const state = classify(row);
    badge.className = 'badge ' + state;
    badge.textContent = labels[state];
    if (row.health?.error) badge.title = row.health.error;
    status.append(badge);
    const latency = cell(state === 'good' ? number.format(row.health.ms) + ' ms' : '—');
    latency.dir = 'ltr';
    const speed = cell(row.speed?.ok ? number.format(row.speed.mbps) + ' Mbps' : '—');
    speed.dir = 'ltr';
    if (row.speed?.error) speed.title = row.speed.error;
    const actions = cell();
    actions.className = 'row-actions';
    actions.append(button('ویرایش', () => openNode(row)), button('حذف', () => removeNodes([row.id]), 'subtle danger'));
    tr.append(select, label, status, latency, speed, actions);
    return tr;
  });
  $('rows').replaceChildren(...table);
  $('empty-nodes').hidden = Boolean(visible.length);
  $('empty-nodes').textContent = nodes.length ? 'کانفیگی با این فیلتر پیدا نشد.' : 'برای شروع یک کانفیگ یا فایل عمومی GitHub اضافه کنید.';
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
    notify(number.format(removed) + ' کانفیگ حذف شد.');
  } catch (error) {
    notify(error.message, true);
  }
}
$('delete-selected').addEventListener('click', () => {
  if (confirm('کانفیگ‌های انتخاب‌شده حذف شوند؟')) removeNodes([...checked]);
});
$('purge').addEventListener('click', () => {
  if (confirm('همهٔ کانفیگ‌های نامعتبر حذف شوند؟')) removeNodes([], 'invalid');
});

async function scan(speed) {
  if (scanJob) {
    scanJob.cancelled = true;
    $('scan-progress').textContent = 'در حال پایان آزمون‌های جاری…';
    return;
  }
  const available = checked.size ? nodes.filter(row => checked.has(row.id)) : visibleRows();
  const ids = available.filter(row => speed ? classify(row) === 'good' : classify(row) !== 'invalid').map(row => row.id);
  scanJob = { speed, cancelled: false };
  const totals = { passed: 0, failed: 0, errors: 0 };
  const action = $(speed ? 'speed' : 'scan');
  const label = action.textContent;
  action.textContent = 'توقف آزمون';
  renderActions(available);
  try {
    for (let index = 0; index < ids.length && !scanJob.cancelled; index += 8) {
      $('scan-progress').textContent = number.format(Math.min(index + 8, ids.length)) + ' از ' + number.format(ids.length);
      const summary = await send('scan', { ids: ids.slice(index, index + 8), speed });
      for (const key of Object.keys(totals)) totals[key] += summary[key];
      if (!summary.passed && !summary.failed && summary.errors) throw new Error('آزمون اتصال پاسخ نگرفت.');
    }
    $('scan-progress').textContent = [
      number.format(totals.passed) + ' موفق', number.format(totals.failed) + ' ناموفق',
      totals.errors && number.format(totals.errors) + ' خطای همراه'
    ].filter(Boolean).join(' · ');
  } catch (error) {
    $('scan-progress').textContent = '';
    notify(error.message, true);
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
  $('node-title').textContent = row ? 'ویرایش کانفیگ' : 'افزودن کانفیگ';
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
    catch (error) { $(errorId).textContent = error.message; }
    finally { if (submit) submit.disabled = false; }
  });
}

function imported(summary) {
  $('node-dialog').close();
  notify([
    number.format(summary.added) + ' افزوده',
    summary.invalid && number.format(summary.invalid) + ' نامعتبر',
    summary.duplicates && number.format(summary.duplicates) + ' تکراری',
    summary.truncated && 'ظرفیت فهرست پر شد'
  ].filter(Boolean).join(' · '));
}

submission('node-form', 'node-error', async () => {
  const raw = $('raw-node').value.trim();
  if (!raw) throw new Error('کانفیگ را وارد کنید.');
  if (editingNode) {
    await send('editNode', { id: editingNode, raw });
    $('node-dialog').close();
    notify('کانفیگ ذخیره شد.');
  } else imported(await send('import', { raw }));
});
submission('feed-form', 'feed-error', async () => imported(await send('feed', { url: $('github-url').value })));

$('free-count').max = LIMIT;
$('free-feed').addEventListener('submit', async event => {
  event.preventDefault();
  if (freeJob) {
    freeJob.cancelled = true;
    $('free-result').textContent = 'در حال پایان آزمون‌های جاری…';
    return;
  }
  const count = $('free-count').valueAsNumber;
  const submit = event.submitter;
  const label = submit.textContent;
  freeJob = { cancelled: false };
  $('free-count').readOnly = true;
  submit.textContent = 'توقف دریافت';
  $('free-result').textContent = 'در حال دریافت از GitHub…';
  renderActions();
  let added = 0, tested = 0, truncated = false;
  try {
    await chrome.storage.local.set({ freeCount: count });
    const { candidates } = await send('freeCandidates', { count });
    while (!freeJob.cancelled && tested < candidates.length && added < count && !truncated) {
      const batch = candidates.slice(tested, tested + Math.min(4, count - added));
      $('free-result').textContent = 'در حال آزمون · ' + number.format(tested) + ' بررسی‌شده · ' +
        number.format(added) + ' سالم';
      const summary = await send('freeBatch', { candidates: batch });
      tested += batch.length;
      added += summary.added;
      truncated = summary.truncated;
    }
    $('free-result').textContent = [
      freeJob.cancelled && 'آزمون متوقف شد',
      added ? number.format(added) + ' کانفیگ سالم اضافه شد'
        : !freeJob.cancelled && (tested ? 'کانفیگ سالمی در آزمون پیدا نشد' : 'کانفیگ جدیدی پیدا نشد'),
      tested && number.format(tested) + ' آزمون',
      truncated && 'ظرفیت فهرست پر است'
    ].filter(Boolean).join(' · ');
  } catch (error) {
    $('free-result').textContent = '';
    notify(error.message, true);
  } finally {
    submit.textContent = label;
    $('free-count').readOnly = false;
    freeJob = undefined;
    renderActions();
  }
});

function openSubscription(subscription) {
  editingSubscription = subscription?.id;
  $('subscription-title').textContent = subscription ? 'ویرایش اشتراک' : 'افزودن اشتراک';
  $('save-subscription').textContent = subscription ? 'ذخیره و به‌روزرسانی' : 'افزودن کانفیگ‌ها';
  $('subscription-name').value = subscription?.label || '';
  $('subscription-url').value = subscription?.url || '';
  $('subscription-error').textContent = '';
  $('subscription-dialog').showModal();
}
$('add-subscription').addEventListener('click', () => openSubscription());

async function updateSubscription(args, permissionUrl = args.url) {
  const address = subscriptionAddress(permissionUrl);
  if (!await chrome.permissions.request({ origins: [address.origin] })) {
    throw new Error('اجازهٔ دسترسی به دامنهٔ اشتراک داده نشد.');
  }
  const summary = await send('updateSubscription', args);
  notify([
    number.format(summary.total) + ' کانفیگ در اشتراک',
    summary.added && number.format(summary.added) + ' کانفیگ جدید',
    summary.removed && number.format(summary.removed) + ' کانفیگ از اشتراک خارج شد',
    summary.truncated && 'ظرفیت فهرست پر شد'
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
    notify(error.message, true);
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
      number.format(counts.get(subscription.id) || 0) + ' کانفیگ',
      dateTime.format(subscription.updatedAt)
    ].join(' · ');
    description.append(name, details);
    const actions = document.createElement('div');
    actions.className = 'subscription-actions';
    const busy = pendingSubscriptions.has(subscription.id);
    const refresh = button(busy ? 'در حال دریافت…' : 'به‌روزرسانی', () => refreshSubscription(subscription), '');
    const edit = button('ویرایش', () => openSubscription(subscription));
    const remove = button('حذف', async () => {
      if (!confirm('اشتراک و کانفیگ‌های اختصاصی آن حذف شوند؟')) return;
      try { await send('deleteSubscription', { id: subscription.id }); }
      catch (error) { notify(error.message, true); }
    }, 'subtle danger');
    for (const action of [refresh, edit, remove]) action.disabled = busy;
    actions.append(refresh, edit, remove);
    row.append(description, actions);
    return row;
  });
  if (!rows.length) {
    const empty = document.createElement('p');
    empty.className = 'empty';
    empty.textContent = 'لینک اشتراک V2Ray را اضافه کنید.';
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
    details.textContent = profile.domains.join(', ') + ' · ' + number.format(profile.resolvers.length) + ' resolver';
    description.append(label, details);
    const actions = document.createElement('div');
    actions.className = 'row-actions';
    actions.append(button('ویرایش', () => openMaster(profile)), button('حذف', async () => {
      if (!confirm('پروفایل حذف شود؟')) return;
      try { await send('deleteMaster', { id: profile.id }); }
      catch (error) { notify(error.message, true); }
    }, 'subtle danger'));
    row.append(description, actions);
    return row;
  });
  if (!rows.length) {
    const empty = document.createElement('p');
    empty.className = 'empty';
    empty.textContent = 'یک پروفایل با دامنه‌ و resolverهای سرور خود بسازید.';
    rows.push(empty);
  }
  $('master-list').replaceChildren(...rows);
}

function openMaster(profile) {
  editingMaster = profile?.id;
  $('master-title').textContent = profile ? 'ویرایش پروفایل Master DNS' : 'پروفایل Master DNS';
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
    throw new Error('نام، دامنه‌ها، resolverها و کلید متناسب با رمزگذاری را بررسی کنید.');
  }
  await send('saveMaster', { profile });
  $('master-dialog').close();
  notify('پروفایل ذخیره شد.');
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
  $('bridge-state').textContent = status.bridge ? 'هستهٔ اتصال آماده است' : 'هستهٔ اتصال در دسترس نیست';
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
const saved = await chrome.storage.local.get(['nodes', 'masters', 'subscriptions', 'freeCount']);
nodes = saved.nodes || [];
masters = saved.masters || [];
subscriptions = saved.subscriptions || [];
$('free-count').value = saved.freeCount ?? DEFAULT_FREE_COUNT;
renderNodes();
renderMasters();
renderSubscriptions();
bridgeStatus();
