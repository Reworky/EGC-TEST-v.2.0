import { useState } from 'react';
import { getStarsInvoiceLink } from '../api/client';
import { openStarsInvoice } from '../utils/stars';
import { starsApprox, useFundRatio } from '../utils/fundStars';

const EGC_PASS_PERKS = [
  '📤 Лимит вывода +10 000 EXC/мес',
  '✨ +10% EXC за квесты (до 10 000 в месяц)',
  '📈 +5% XP, XP-буст +40% вместо +20%',
  '📂 3-й слот квеста',
  '🔀 В сутки: снятий кулдауна 4 (не 2), бустов 5 (не 3)',
  '🛡️ Страховка провала бесплатно раз в месяц',
  '🔥 Сохранение серии бесплатно раз в месяц',
  '🤝 12% с квестов друзей вместо 10%',
  '🎁 Бесплатный улучшенный сундук каждый день',
  '💰 Донат по играм без наценки клуба',
  '⚡ Вывод EXC: до 12 часов',
  '🔕 Без рекламных вставок',
  '💎 Бейдж в профиле',
];

/** Флагманский Stars-товар — подписка (Telegram Star subscription, 30 дней, автопродление на
 * стороне Telegram, 2026-09-15). В отличие от разовых Stars-покупок это не скрывается после оплаты:
 * без подписки карточка предлагает оформить, с подпиской — показывает, что она оформлена, и срок.
 * Живёт в собственном разделе «EGC Pass» (Battle Pass объединён с подпиской, 2026-09-24). */
export default function EgcPassCard({ profile, price, onPurchased }) {
  const [busy, setBusy] = useState(false);
  const [message, setMessage] = useState(null);
  const fundRatio = useFundRatio();

  async function handleBuy(itemType = 'EGC_PASS') {
    setBusy(true);
    setMessage(null);
    try {
      const invoice = await getStarsInvoiceLink(itemType);
      if (!invoice.success) {
        setMessage(invoice.message);
        return;
      }
      const status = await openStarsInvoice(invoice.url);
      if (status === 'paid') {
        setMessage('✅ EGC Pass активирован!');
        await new Promise(r => setTimeout(r, 800));
        await onPurchased();
      } else if (status === 'failed') {
        setMessage('Платёж не прошёл. Попробуйте ещё раз.');
      }
    } catch (e) {
      setMessage(e.message || 'Не удалось открыть оплату.');
    } finally {
      setBusy(false);
    }
  }

  function openGift() {
    const tg = window.Telegram?.WebApp;
    const url = 'https://t.me/invitetogamebot?start=passgift';
    if (tg) tg.openTelegramLink(url); else window.open(url, '_blank', 'noopener');
  }

  const active = profile?.hasEgcPass;

  return (
    <div style={{
      margin: '0 16px 16px', background: 'linear-gradient(135deg, rgba(124,58,237,0.16), rgba(124,58,237,0.05))',
      border: '1px solid rgba(167,139,250,0.4)', borderRadius: 18, padding: '16px 18px',
    }}>
      <div style={{ display: 'flex', alignItems: 'center', gap: 10, marginBottom: 10 }}>
        <span style={{ fontSize: 22 }}>⭐</span>
        <div style={{ fontSize: 16, fontWeight: 700, color: '#e9d5ff' }}>EGC Pass</div>
        {active && <span style={{ marginLeft: 'auto', fontSize: 11, fontWeight: 600, color: '#4ade80', background: 'rgba(74,222,128,0.12)', padding: '3px 8px', borderRadius: 8 }}>ОФОРМЛЕНА</span>}
      </div>
      <div style={{ display: 'flex', flexDirection: 'column', gap: 16, marginBottom: 12 }}>
        {EGC_PASS_PERKS.map(p => (
          <div key={p} style={{ fontSize: 12.5, lineHeight: 1.45, color: 'rgba(255,255,255,0.7)' }}>{p}</div>
        ))}
      </div>
      {message && <div style={{ fontSize: 12, color: 'rgba(255,255,255,0.85)', marginBottom: 10 }}>{message}</div>}
      {active && (
        <div style={{ fontSize: 12.5, color: '#e9d5ff', marginBottom: 10 }}>
          📊 Что Pass дал в этом месяце: {profile?.egcPassBoostUsedThisMonth > 0
            ? <b>+{profile.egcPassBoostUsedThisMonth.toLocaleString('ru-RU')} EXC к наградам{fundRatio != null ? ` (${starsApprox(profile.egcPassBoostUsedThisMonth, fundRatio)})` : ''}</b>
            : 'бонус появится после ближайших квестов'}
        </div>
      )}
      {active ? (
        <div style={{ fontSize: 12.5, color: 'rgba(255,255,255,0.55)' }}>
          Активна до <b style={{ color: '#e9d5ff' }}>{profile.egcPassActiveUntil}</b>, продлится сама.
          Отмена — в платежах Telegram.
        </div>
      ) : (
        <>
          <button className="quest-btn" disabled={busy} onClick={() => handleBuy('EGC_PASS')} style={{ width: '100%' }}>
            {busy ? '...' : `Оформить — ${price} ⭐ / 30 дней`}
          </button>
        </>
      )}
      <button className="quest-btn quest-btn-secondary" onClick={openGift} style={{ width: '100%', marginTop: 8 }}>
        🎁 Подарить Pass другу
      </button>
    </div>
  );
}
