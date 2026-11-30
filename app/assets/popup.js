import { bestNodes } from './profiles.mjs';
import { $, number, send } from './ui.mjs';

let model = { state: 'idle' };
let selection = { mode: 'v2ray', node: 'best', master: '' };
let busy = true;
let powerPending = false;
const modes = [...document.querySelectorAll('[data-mode]')];

function option(value, text) {
  return new Option(text, value);
}

function showError(message = '') {
  $('popup-error').textContent = message;
  $('popup-error').hidden = !message;
}

async function load() {
  const saved = await chrome.storage.local.get(['nodes', 'masters', 'selection']);
  const nodes = (saved.nodes || []).filter(row => row.node && !row.health?.invalid);
  const preferred = bestNodes(nodes);
  selection = { ...selection, ...saved.selection };
  $('node').replaceChildren(
    option('best', preferred.length ? 'سریع‌ترین کانفیگ سالم' : 'سریع‌ترین کانفیگ سالم (آزمون لازم است)'),
    ...nodes.map(row => option(row.id, row.label))
  );
  $('master').replaceChildren(option('', 'انتخاب پروفایل'), ...(saved.masters || []).map(row => option(row.id, row.label)));
  if (!nodes.some(row => row.id === selection.node)) selection.node = 'best';
  $('node').value = selection.node;
  $('master').value = selection.master;
  if (!$('master').value) selection.master = '';
}

function render() {
  const { state, bridge, active } = model;
  const waiting = powerPending && !active && selection.mode !== 'v2ray' ? 'در انتظار آماده‌شدن Master DNS…' : 'در حال بررسی…';
  $('state').textContent = busy ? waiting : { connected: 'متصل', idle: 'قطع', interrupted: 'اتصال دچار اختلال است' }[state];
  $('connection').dataset.state = busy ? 'pending' : state;
  $('active-profile').textContent = active ? [active.label, state === 'connected' ? number.format(active.ms) + ' ms' : ''].filter(Boolean).join(' · ') : '';
  $('active-profile').hidden = !active;
  $('power').setAttribute('aria-label', active ? 'قطع اتصال' : 'اتصال');
  $('power').disabled = busy || (!bridge && !active);
  $('popup-dot').className = 'dot' + (bridge ? ' good' : '');
  $('popup-bridge').textContent = bridge ? 'هستهٔ اتصال آماده است' : 'هستهٔ اتصال در دسترس نیست';
  for (const element of modes) {
    element.setAttribute('aria-pressed', element.dataset.mode === selection.mode);
    element.disabled = busy || Boolean(active);
  }
  $('node-field').hidden = selection.mode === 'master';
  $('master-field').hidden = selection.mode === 'v2ray';
  for (const id of ['node', 'master']) $(id).disabled = busy || Boolean(active);
}

async function setSelection(key, value) {
  selection[key] = value;
  render();
  await chrome.storage.local.set({ selection });
}

for (const element of modes) element.addEventListener('click', () => setSelection('mode', element.dataset.mode));
$('node').addEventListener('change', event => setSelection('node', event.target.value));
$('master').addEventListener('change', event => setSelection('master', event.target.value));
$('dashboard').addEventListener('click', () => chrome.runtime.openOptionsPage());
$('power').addEventListener('click', async () => {
  busy = true;
  powerPending = true;
  showError();
  render();
  try {
    await chrome.storage.local.set({ selection });
    model = await send(model.active ? 'disconnect' : 'connect');
  } catch (error) {
    showError(error.message);
    model = await send('status').catch(() => model);
  } finally {
    busy = false;
    powerPending = false;
    render();
  }
});
try {
  await load();
  model = await send('status');
} catch (error) {
  showError(error.message);
} finally {
  busy = false;
  render();
}
setInterval(async () => {
  if (busy) return;
  const status = await send('status').catch(() => null);
  if (!busy && status) {
    model = status;
    render();
  }
}, 5000);
