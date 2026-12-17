import { useState } from 'react';
import { useNavigate } from 'react-router-dom';
import { getSiteShopLink } from '../api/client';
import './QuestsPage.css';

// 17.12.2026 (владелец): магазин в мини-аппе скрыт. Покупки только за рубли и только на сайте; вывод рублей остаётся в кошельке.
export default function ShopSitePage() {
  const navigate = useNavigate();
  const [busy, setBusy] = useState(false);

  async function openSite() {
    setBusy(true);
    let url = 'https://egc-club.online/shop';
    try {
      const data = await getSiteShopLink();
      if (data?.url) url = data.url;
    } catch { /* откроем сайт без входа */ }
    setBusy(false);
    const tg = window.Telegram?.WebApp;
    if (tg?.openLink) tg.openLink(url); else window.open(url, '_blank', 'noopener');
  }

  return (
    <div className="quests-page" style={{ padding: 16 }}>
      <h2>Магазин наград</h2>
      <p>Покупки за рубли - на сайте egc-club.online. Вывести рубли можно в кошельке.</p>
      <button className="quest-btn" disabled={busy} onClick={openSite}>Открыть магазин на сайте</button>
      <button className="quest-btn shop-btn-alt" style={{ marginTop: 10 }} onClick={() => navigate('/wallet')}>Кошелёк и вывод</button>
    </div>
  );
}
