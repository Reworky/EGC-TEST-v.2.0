import { useEffect, useRef, useState } from 'react';
import { getChannelPrompt, checkChannelSubscription } from '../../api/client';
import { errorText } from '../../utils/errorText';
import './quests3.css';

// Подписка на канал прямо в квесте (07.12.2026): открыть канал → «Я подписался» → квест берётся сразу.
const NO_ANSWER = 'Нет ответа от сервера. Проверь интернет и попробуй ещё раз.';

export default function ChannelGate({ onDone }) {
  const [prompt, setPrompt] = useState(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState(null);
  const sending = useRef(false);

  useEffect(() => { getChannelPrompt().then(setPrompt).catch(e => setError(errorText(e, NO_ANSWER))); }, []);

  function openChannel() {
    const tg = window.Telegram?.WebApp;
    if (tg) tg.openTelegramLink(prompt.url); else window.open(prompt.url, '_blank', 'noopener');
  }

  async function check() {
    if (sending.current) return;
    sending.current = true;
    setBusy(true);
    setError(null);
    try {
      const res = await checkChannelSubscription();
      if (res.success) await onDone(); else setError(res.message);
    } catch (e) {
      setError(errorText(e, NO_ANSWER));
    } finally {
      sending.current = false;
      setBusy(false);
    }
  }

  return (
    <div className="glink">
      <div className="glink-title">Подпишись на канал клуба</div>
      <div className="glink-hint">
        Подписываясь, ты принимаешь правила клуба.
        {prompt?.manualApproval && ' Заявку на вступление проверит админ, обычно недолго.'}
      </div>
      <button className="quest-btn" disabled={!prompt?.url} onClick={openChannel}>📢 Открыть канал</button>
      <button className="quest-btn glink-alt" disabled={busy} onClick={check}>{busy ? 'Проверяем...' : '✅ Я подписался'}</button>
      {error && <div className="quest-message glink-error">{error}</div>}
    </div>
  );
}
