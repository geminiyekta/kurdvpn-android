const languages = { ckb: 0, fa: 1, en: 2 };
const saved = localStorage.getItem('kurdvpn-language');
export const language = Object.hasOwn(languages, saved) ? saved : 'ckb';

const response = await fetch(new URL('./strings.json', import.meta.url));
const catalog = await response.json();
const legacy = new Map(Object.entries(catalog).map(([key, [, persian]]) => [persian, key]));
const locale = { ckb: 'ckb-IQ', fa: 'fa-IR', en: 'en-US' }[language];
export const number = new Intl.NumberFormat(locale, { maximumFractionDigits: 2 });
export const dateTime = new Intl.DateTimeFormat(locale, { dateStyle: 'short', timeStyle: 'short' });

export function t(key, values = {}) {
  const pattern = catalog[key]?.[languages[language]] ?? key;
  return pattern.replace(/\{(\w+)\}/g, (match, name) => values[name] ?? match);
}

export function translatedError(message) {
  if (typeof message !== 'string' || !message) return t('operationFailed');
  if (message.startsWith('@httpError:')) return t('httpError', { code: message.split(':')[1] });
  if (message.startsWith('@')) return t(message.slice(1));
  return t(legacy.get(message) ?? message);
}

export function initLanguage() {
  document.documentElement.lang = language;
  document.documentElement.dir = language === 'en' ? 'ltr' : 'rtl';
  for (const element of document.querySelectorAll('[data-i18n]')) element.textContent = t(element.dataset.i18n);
  for (const element of document.querySelectorAll('[data-i18n-aria]')) element.setAttribute('aria-label', t(element.dataset.i18nAria));
  for (const element of document.querySelectorAll('[data-i18n-placeholder]')) element.placeholder = t(element.dataset.i18nPlaceholder);
  const control = document.getElementById('language-control');
  if (!control) return;
  const picker = document.createElement('select');
  picker.id = 'language';
  picker.className = 'language-select';
  picker.dir = 'auto';
  picker.setAttribute('aria-label', t('language'));
  picker.append(new Option('کوردیی سۆرانی', 'ckb'), new Option('فارسی', 'fa'), new Option('English', 'en'));
  picker.value = language;
  picker.addEventListener('change', async () => {
    localStorage.setItem('kurdvpn-language', picker.value);
    await globalThis.KurdNative?.control('language', { language: picker.value }).catch(() => {});
    location.reload();
  });
  control.replaceChildren(picker);
}
