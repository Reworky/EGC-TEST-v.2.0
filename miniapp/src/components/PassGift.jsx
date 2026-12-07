import { useRef, useState } from 'react';
import { createPassGift } from '../api/client';
import { openStarsInvoice } from '../utils/stars';
import { errorText } from '../utils/errorText';

// Подарок EGC Pass внутри мини-аппа (07.12.2026): ник друга → счёт в звёздах. Цена та же, что у своей подписки.
export default function PassGift({ price }) {
  const [open, setOpen] = useState(false);
  const [nickname, setNickname] = useState('');
  const [busy, setBusy] = useState(false);
  const [message, setMessage] = useState(null);
  const sending = useRef(false);

  async function send() {
    if (sending.current || !nickname.trim()) return;
    sending.current = true;
    setBusy(true);
    setMessage(null);
    try {
      const gift = await createPassGift(nickname.trim());
      if (!gift.success) {
        setMessage(gift.message);
        return;
      }
      const status = await openStarsInvoice(gift.url);
      if (status === 'paid') {
        setMessage(`🎁 Подарок отправлен: ${gift.recipient} получает Pass на 30 дней.`);
        setNickname('');
      } else if (status === 'failed') {
        setMessage('Платёж не прошёл. Попробуйте ещё раз.');
      }
    } catch (e) {
      setMessage(e.response || e.request ? errorText(e) : e.message || 'Не удалось открыть оплату.');
    } finally {
      sending.current = false;
      setBusy(false);
    }
  }

  if (!open) {
    return (
      <button className="quest-btn quest-btn-secondary" onClick={() => setOpen(true)} style={{ width: '100%', marginTop: 8 }}>
        🎁 Подарить Pass другу
      </button>
    );
  }

  return (
    <div style={{ marginTop: 12, paddingTop: 12, borderTop: '1px solid rgba(167,139,250,0.3)' }}>
      <div style={{ fontSize: 13, fontWeight: 700, color: '#e9d5ff', marginBottom: 4 }}>Подарок другу: 30 дней Pass</div>
      <div style={{ fontSize: 12, color: 'rgba(255,255,255,0.6)', marginBottom: 8 }}>
        Тебе +1 000 EXC, другу +500 EXC. Без автопродления.
      </div>
      <input type="text" className="quest-text-input" value={nickname} placeholder="Ник друга в клубе"
        autoCorrect="off" spellCheck={false}
        onChange={e => setNickname(e.target.value)} onKeyDown={e => { if (e.key === 'Enter') send(); }} />
      <button className="quest-btn" disabled={busy || !nickname.trim()} onClick={send} style={{ width: '100%', marginTop: 8 }}>
        {busy ? 'Секунду...' : `Подарить за ${price} ⭐`}
      </button>
      {message && <div style={{ fontSize: 12.5, color: 'rgba(255,255,255,0.85)', marginTop: 8 }}>{message}</div>}
    </div>
  );
}
