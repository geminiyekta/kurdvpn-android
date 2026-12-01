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
