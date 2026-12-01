// Сохранённые ответы сервера: магазин показывает их сразу и обновляет в фоне. Ключ привязан к игроку Telegram.
// Это только для показа: покупку включаем после получения свежих данных.
const PREFIX = 'egc_saved1:';

const keyFor = name => `${PREFIX}${window.Telegram?.WebApp?.initDataUnsafe?.user?.id ?? 'anon'}:${name}`;

export function peekSaved(name) {
  try { return JSON.parse(localStorage.getItem(keyFor(name))); } catch { return null; }
}

export function save(name, data) {
  try { localStorage.setItem(keyFor(name), JSON.stringify(data)); } catch { /* переполнено или недоступно: работаем без сохранения */ }
  return data;
}
