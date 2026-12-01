import { bestNodes } from './profiles.mjs';
import { $, number, send } from './ui.mjs';
import { initLanguage, t, translatedError } from './i18n.mjs';

const controls = [
  { engine: 'v2ray', field: 'node', name: 'V2Ray' },
  { engine: 'master', field: 'master', name: 'Master DNS' }
];

let model = { state: 'idle' };
let selection = { node: 'best', master: '' };
let loading = true;
let operation;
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

function pendingOperation() {
  if (operation) return operation;
  if (!model.pendingAttempt) return null;
  const before = engines(model.active?.mode);
  const target = engines(model.pendingMode);
  const engine = controls.some(control => control.engine === model.pendingEngine) ? model.pendingEngine
    : controls.find(control => before[control.engine] !== target[control.engine])?.engine;
  return { id: model.pendingAttempt, engine, cancellable: true };
}

function render() {
  const { state, active } = model;
  const enabled = engines(active?.mode);
  const pending = pendingOperation();
  const waiting = loading || Boolean(pending);
  const globalState = active ? state : waiting ? 'checking' : 'idle';
  $('state').textContent = t(globalState);
  $('connection').dataset.state = active ? state : waiting ? 'pending' : state;
  $('route-latency').hidden = state !== 'connected' || !Number.isFinite(active?.ms);
  if (!$('route-latency').hidden) $('route-latency').textContent = number.format(active.ms) + ' ms';

  for (const { engine, field, name } of controls) {
    const activeEngine = enabled[engine];
    const changing = pending?.engine === engine;
    const canCancel = changing && pending.cancellable && !pending.cancelling;
    const power = $(engine + '-toggle');
    const card = power.closest('.engine');
    const status = changing ? pending.cancelling ? 'cancelling' : 'connecting' : activeEngine ? state : 'idle';
    card.dataset.state = changing ? 'pending' : activeEngine ? state : 'idle';
    power.dataset.action = canCancel ? 'cancel' : changing ? 'wait' : 'power';
    power.disabled = waiting && !canCancel;
    const action = canCancel ? 'cancelEngine' : changing ? status : activeEngine ? 'disconnectEngine' : 'connectEngine';
    power.setAttribute('aria-label', t(action, { name }));
    if (changing) power.removeAttribute('aria-pressed');
    else power.setAttribute('aria-pressed', String(activeEngine));
    $(engine + '-state').textContent = t(status);
    $(field).disabled = loading || activeEngine || changing;
  }
}

async function cancel(pending) {
  ++revision;
  operation = { ...pending, cancelling: true };
  showError();
  render();
  try {
    model = await send('cancelEngine', { attemptId: pending.id });
  } catch (error) {
    showError(error.message);
    model = await send('status').catch(() => model);
  } finally {
    operation = undefined;
    render();
  }
}

async function toggle(engine) {
  const pending = pendingOperation();
  if (pending) {
    if (pending.engine === engine && pending.cancellable && !pending.cancelling) await cancel(pending);
    return;
  }
  if (loading) return;
  const target = engines(model.active?.mode);
  target[engine] = !target[engine];
  const id = crypto.randomUUID();
  const started = ++revision;
  operation = { id, engine, cancellable: target.v2ray || target.master };
  showError();
  render();
  try {
    await chrome.storage.local.set({ selection });
    if (started !== revision) return;
    const result = await send('setEngines', { ...target, attemptId: id, engine });
    if (started === revision) model = result;
  } catch (error) {
    if (started !== revision) return;
    showError(error.message);
    const status = await send('status').catch(() => null);
    if (status && started === revision) model = status;
  } finally {
    if (started === revision) {
      operation = undefined;
      render();
    }
  }
}

for (const { engine, field } of controls) {
  $(field).addEventListener('change', () => {
    selection[field] = $(field).value;
    chrome.storage.local.set({ selection }).catch(error => showError(error.message));
  });
  $(engine + '-toggle').addEventListener('click', () => toggle(engine));
}

initLanguage();
try {
  await load();
  model = await send('status');
} catch (error) {
  showError(error.message);
} finally {
  loading = false;
  render();
}
setInterval(async () => {
  if (loading || operation) return;
  const started = revision;
  const status = await send('status').catch(() => null);
  if (!operation && started === revision && status) {
    model = status;
    render();
  }
}, 1800);
