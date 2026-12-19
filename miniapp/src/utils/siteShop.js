import { getSiteShopLink } from '../api/client';

// 17.12.2026 (владелец): покупки товаров - только на сайте за рубли. Мини-апп открывает магазин сайта сразу со входом.
// to: 'stars' или 'cs2' - сайт сразу прокрутит к этому разделу, а не оставит на общей витрине
export async function openSiteShop(to) {
  let url = 'https://egc-club.online/shop' + (to ? `?to=${to}` : '');
  try {
    const data = await getSiteShopLink(to);
    if (data?.url) url = data.url;
  } catch { /* откроем сайт без входа */ }
  const tg = window.Telegram?.WebApp;
  if (tg?.openLink) tg.openLink(url); else window.open(url, '_blank', 'noopener');
}
