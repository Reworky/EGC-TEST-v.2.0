import { useState } from 'react';
import { confirmPhone } from '../api/client';
import '../pages/QuestsPage.css';
import '../pages/ShopPage.css';
import '../pages/ReferralsPage.css';

// Номер подтверждается через Telegram (requestContact): нужен для вывода рублями, TON и звёздами.
export default function PhoneGate({ onConfirmed, again }) {
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState(null);

  function handleRequest() {
    const tg = window.Telegram?.WebApp;
    if (!tg?.requestContact) {
      setError('Обновите Telegram до версии 6.9 или выше.');
      return;
    }
    setBusy(true);
    setError(null);
    try {
      tg.requestContact((ok, event) => {
        if (!ok) {
          setBusy(false);
          setError('Без номера вывод недоступен.');
          return;
        }
        // Номер приходит боту от самого Telegram; приложению его не передаём (сервер берёт только номер, сохранённый ботом).
        // Бот получает контакт не мгновенно, поэтому проверяем несколько раз.
        let tries = 0;
        const check = () => {
          tries += 1;
          confirmPhone()
            .then(res => {
              if (res.success) { setBusy(false); onConfirmed(); }
              else if (tries < 8) setTimeout(check, 1200);
              else { setBusy(false); setError(res.message); }
            })
            .catch(() => {
              if (tries < 8) setTimeout(check, 1200);
              else { setBusy(false); setError('Ошибка сети. Попробуйте ещё раз.'); }
            });
        };
        check();
      });
    } catch (e) {
      setBusy(false);
      setError('Не удалось запросить номер. Попробуйте ещё раз.');
    }
  }

  return (
    <div className="ref-link-card" style={{ margin: '16px', textAlign: 'center' }}>
      <div style={{ fontSize: 40, marginBottom: 12 }}>📱</div>
      <div className="ref-link-label">{again ? 'Подтверди номер ещё раз' : 'Подтверждение телефона'}</div>
      <p className="shop-desc">
        {again
          ? 'Мы усилили проверку страны. Это нужно сделать один раз.'
          : 'Нужно для вывода, один раз. По номеру определяется страна.'}
      </p>
      <button className="quest-btn" disabled={busy} onClick={handleRequest}>
        {busy ? 'Ожидание Telegram...' : '📲 Подтвердить номер'}
      </button>
      {error && <div className="quest-message" style={{ marginTop: 10 }}>{error}</div>}
    </div>
  );
}
