import { useState } from 'react';
import { createPortal } from 'react-dom';
import { useNavigate } from 'react-router-dom';
import { CURRENT_UPDATE, UPDATES_ENABLED } from '../data/updates';
import { useTelegramBack } from '../hooks/useTelegramBack';
import './UpdatesPopup.css';

const SEEN_KEY = 'egc_seen_update';

function alreadySeen(id) {
  try { return localStorage.getItem(SEEN_KEY) === id; } catch { return false; }
}

/** Окно «Что нового»: один раз на обновление. force - показать всегда (для превью). */
export default function UpdatesPopup({ update = CURRENT_UPDATE, force = false }) {
  const navigate = useNavigate();
  const [open, setOpen] = useState(() => !!update && (force || (UPDATES_ENABLED && !alreadySeen(update.id))));
  const close = () => {
    try { localStorage.setItem(SEEN_KEY, update.id); } catch { /* приватный режим - покажем ещё раз */ }
    setOpen(false);
  };
  useTelegramBack(open, close);
  if (!open) return null;

  const go = to => { close(); navigate(to); };

  return createPortal(
    <div className="upd-overlay" onClick={close}>
      <div className="upd-card" role="dialog" aria-label={update.title} onClick={e => e.stopPropagation()}>
        <div className="upd-glow" />
        <div className="upd-title">{update.title}</div>
        {update.subtitle && <div className="upd-sub">{update.subtitle}</div>}
        <div className="upd-list">
          {update.items.map(it => (
            <button key={it.title} type="button" className="upd-item" onClick={() => (it.to ? go(it.to) : null)}>
              {it.icon && <span className="upd-icon">{it.icon}</span>}
              <span className="upd-text"><b>{it.title}</b><span>{it.text}</span></span>
              {it.to && <i className="upd-arrow">›</i>}
            </button>
          ))}
        </div>
        <button type="button" className="upd-btn" onClick={close}>{update.button || 'Понятно'}</button>
      </div>
    </div>,
    document.body,
  );
}
