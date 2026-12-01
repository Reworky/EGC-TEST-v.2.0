const fmt = n => n.toLocaleString('ru-RU');

/** Плитка магазина: картинка (или крупный значок), название, цена. progress - доля накопленного (0..1), когда EXC не хватает. */
export default function Tile({ image, emoji, title, sub, price, badge, progress, dim, wide, cover, onClick }) {
  return (
    <button type="button" className={`tile ${wide ? 'tile-wide' : ''} ${dim ? 'tile-dim' : ''}`} onClick={onClick}>
      <span className={`tile-art ${cover ? 'tile-art-cover' : ''}`}>
        {image
          ? <img src={image} alt="" loading="lazy" decoding="async" onError={e => { e.currentTarget.style.visibility = 'hidden'; }} />
          : <span className="tile-emoji">{emoji}</span>}
        {badge && <span className="tile-badge">{badge}</span>}
      </span>
      {title && <span className="tile-title">{title}</span>}
      {sub && <span className="tile-sub">{sub}</span>}
      {price != null && <span className="tile-price">{typeof price === 'number' ? `${fmt(price)} EXC` : price}</span>}
      {progress != null && <span className="tile-progress"><span style={{ width: `${Math.max(4, Math.round(progress * 100))}%` }} /></span>}
    </button>
  );
}
