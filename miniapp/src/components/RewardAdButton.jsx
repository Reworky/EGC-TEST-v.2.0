import { useEffect, useState, useSyncExternalStore } from 'react';
import { getAdStatus, requestAdWatch, invalidateCache } from '../api/client';
import { useAdsgram } from '../hooks/useAdsgram';
import { useAdOffersAllowed } from '../hooks/useAdOffersAllowed';
import { useParticles } from './ParticlesContext';

const BLOCK_ID = import.meta.env.VITE_ADSGRAM_BLOCK_ID;

/** Сообщает всем рекламным блокам на экране, что счётчик показов изменился. */
export const AD_REWARDED_EVENT = 'egc-ad-rewarded';

// На экране показывается только одна кнопка - под самой последней наградой.
let stack = [];
let nextId = 0;
const listeners = new Set();
function emit() { listeners.forEach(l => l()); }
function subscribe(l) { listeners.add(l); return () => listeners.delete(l); }
function topId() { return stack.length ? stack[stack.length - 1] : null; }

/** Кнопка «Ещё EXC за рекламу» сразу после полученной награды. Лимит общий с карточкой AdsGram. */
export default function RewardAdButton({ placement, onRewarded }) {
  const [id] = useState(() => ++nextId);
  const top = useSyncExternalStore(subscribe, topId);
  const allowed = useAdOffersAllowed();
  const [status, setStatus] = useState(null);
  const [busy, setBusy] = useState(false);
  const [message, setMessage] = useState(null);
  const playParticles = useParticles();

  function reload() {
    getAdStatus('ADSGRAM').then(setStatus).catch(() => {});
  }

  useEffect(() => {
    stack = [...stack, id];
    emit();
    reload();
    window.addEventListener(AD_REWARDED_EVENT, reload);
    return () => {
      window.removeEventListener(AD_REWARDED_EVENT, reload);
      stack = stack.filter(x => x !== id);
      emit();
    };
  }, [id]);

  const showAd = useAdsgram({
    blockIds: [BLOCK_ID],
    onReward: () => {
      setMessage('✅ Награда начислена!');
      playParticles?.('streakBonus', 3000);
      setTimeout(() => {
        invalidateCache('wallet');
        window.dispatchEvent(new Event(AD_REWARDED_EVENT));
        onRewarded?.();
      }, 1500);
      setBusy(false);
    },
    onError: () => {
      setMessage('Реклама не загрузилась. Попробуйте позже.');
      setBusy(false);
    },
  });

  async function handleClick() {
    setBusy(true);
    setMessage(null);
    try {
      await requestAdWatch('ADSGRAM', undefined, placement);
      showAd();
    } catch {
      setMessage('Сейчас нет доступных показов, загляните позже.');
      setBusy(false);
    }
  }

  if (!BLOCK_ID || !allowed || !status || top !== id) return null;
  const available = status.remainingToday > 0;
  if (!available && !message) return null;

  return (
    <div className="reward-ad">
      {available && (
        <>
          <button type="button" className="quest-btn" disabled={busy} onClick={handleClick}>
            {busy ? 'Секунду...' : '▶️ Ещё EXC за рекламу'}
          </button>
          <div className="reward-ad-left">Осталось сегодня: {status.remainingToday} из {status.dailyCap}</div>
        </>
      )}
      {message && <div className="quest-message">{message}</div>}
    </div>
  );
}
