import { getSiteShopLink } from '../api/client';

// 17.12.2026 (владелец): покупки товаров - только на сайте за рубли. Мини-апп открывает магазин сайта сразу со входом.
export async function openSiteShop() {
  let url = 'https://egc-club.online/shop';
  try {
    const data = await getSiteShopLink();
    if (data?.url) url = data.url;
  } catch { /* откроем сайт без входа */ }
  const tg = window.Telegram?.WebApp;
  if (tg?.openLink) tg.openLink(url); else window.open(url, '_blank', 'noopener');
}
