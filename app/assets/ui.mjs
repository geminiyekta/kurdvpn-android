import { translatedError } from './i18n.mjs';

export const $ = id => document.getElementById(id);
export { number } from './i18n.mjs';

export async function send(action, args = {}) {
  const reply = await chrome.runtime.sendMessage({ action, ...args });
  if (!reply || reply.error) throw new Error(translatedError(reply?.error || '@bridgeReply'));
  return reply.result;
}

export function button(text, callback, className = 'subtle') {
  const element = document.createElement('button');
  element.type = 'button';
  element.className = className;
  element.textContent = text;
  element.addEventListener('click', callback);
  return element;
}

const iconPaths = {
  edit: 'M12 20h8M5 15l-1 5 5-1L19 9a2 2 0 0 0-5-5L5 15zm8-10 5 5',
  delete: 'M4 7h16M9 7V4h6v3m3 0-1 13H7L6 7m4 4v5m4-5v5',
  refresh: 'M20 5v5h-5M4 19v-5h5m-4-4a7 7 0 0 1 12-4l3 4m-16 4 3 4a7 7 0 0 0 12-4'
};

export function iconButton(icon, label, callback, className = 'subtle') {
  const element = button('', callback, 'action-icon ' + className);
  element.setAttribute('aria-label', label);
  element.title = label;
  const ns = 'http://www.w3.org/2000/svg';
  const svg = document.createElementNS(ns, 'svg');
  svg.setAttribute('viewBox', '0 0 24 24');
  svg.setAttribute('aria-hidden', 'true');
  const path = document.createElementNS(ns, 'path');
  path.setAttribute('d', iconPaths[icon]);
  svg.append(path);
  element.append(svg);
  return element;
}
