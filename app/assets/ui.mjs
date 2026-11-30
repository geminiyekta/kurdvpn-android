export const $ = id => document.getElementById(id);
export const number = new Intl.NumberFormat('fa-IR', { maximumFractionDigits: 2 });

export async function send(action, args = {}) {
  const reply = await chrome.runtime.sendMessage({ action, ...args });
  if (!reply || reply.error) throw new Error(reply?.error || 'افزونه پاسخ نداد.');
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
