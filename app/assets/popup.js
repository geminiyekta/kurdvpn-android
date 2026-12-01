import { bestNodes } from './profiles.mjs';
import { $, number, send } from './ui.mjs';
import { initLanguage, t, translatedError } from './i18n.mjs';

let model = { state: 'idle' };
let selection = { node: 'best', master: '' };
let busy = true;
let changing;
let targetMaster = false;
let revision = 0;

function engines(mode) {
  return { v2ray: mode === 'v2ray' || mode === 'chain', master: mode === 'master' || mode === 'chain' };
}

function showError(message = '') {
  $('popup-error').textContent = message ? translatedError(message) : '';
  $('popup-error').hidden = !message;
}

async function load() {
  const saved = await chrome.storage.local.get(['nodes', 'masters', 'selection']);
  const nodes = (saved.nodes || []).filter(row => row.node && !row.health?.invalid);
  selection = { ...selection, ...saved.selection };
  $('node').replaceChildren(
    new Option(t(bestNodes(nodes).length ? 'fastest' : 'fastestNeedsTest'), 'best'),
    ...nodes.map(row => new Option(row.label, row.id))
  );
  $('master').replaceChildren(new Option(t('selectProfile'), ''),
    ...(saved.masters || []).map(row => new Option(row.label, row.id)));
  $('node').value = nodes.some(row => row.id === selection.node) ? selection.node : 'best';
  $('master').value = selection.master;
  selection = { node: $('node').value, master: $('master').value };
}

function render() {
  const { state, active, pendingMode } = model;
  const enabled = engines(active?.mode);
  const target = engines(pendingMode);
  const waiting = busy || Boolean(pendingMode);
  const waitingForMaster = (targetMaster || target.master) && !enabled.master;
  $('state').textContent = waiting ? t(waitingForMaster ? 'waitingMaster' : 'checking') : t(state);
  $('connection').dataset.state = waiting ? 'pending' : state;
  $('active-profile').textContent = active
    ? [active.label, state === 'connected' ? number.format(active.ms) + ' ms' : ''].filter(Boolean).join(' · ')
    : '';
  $('active-profile').hidden = !active;
  for (const [engine, field] of [['v2ray', 'node'], ['master', 'master']]) {
    const activeEngine = enabled[engine];
    const toggle = $(engine + '-toggle');
    toggle.disabled = waiting;
    toggle.setAttribute('aria-checked', String(activeEngine));
    const changingEngine = changing === engine || (pendingMode && target[engine] !== activeEngine);
    $(engine + '-state').textContent = t(changingEngine ? 'updating' : activeEngine ? state : 'idle');
    $(field).disabled = waiting || activeEngine;
  }
}

for (const [engine, field] of [['v2ray', 'node'], ['master', 'master']]) {
  $(field).addEventListener('change', () => {
    selection[field] = $(field).value;
    chrome.storage.local.set({ selection }).catch(error => showError(error.message));
  });
  $(engine + '-toggle').addEventListener('click', async () => {
    if (busy || model.pendingMode) return;
    const target = engines(model.active?.mode);
    target[engine] = !target[engine];
    revision++;
    busy = true;
    changing = engine;
    targetMaster = target.master;
    showError();
    render();
    try {
      await chrome.storage.local.set({ selection });
      model = await send('setEngines', target);
    } catch (error) {
      showError(error.message);
      model = await send('status').catch(() => model);
    } finally {
      busy = false;
      changing = undefined;
      targetMaster = false;
      render();
    }
  });
}

initLanguage();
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
  const started = revision;
  const status = await send('status').catch(() => null);
  if (!busy && started === revision && status) {
    model = status;
    render();
  }
}, 2500);
