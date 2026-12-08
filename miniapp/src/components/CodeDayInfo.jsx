import { useState } from 'react';
import { getChannelPrompt } from '../api/client';

// Что такое «код дня» (08.12.2026): содержимое окна, которое открывается вопросом под замком вывода.
export default function CodeDayInfo({ need }) {
  const [failed, setFailed] = useState(false);

  async function openChannel() {
    setFailed(false);
    try {
      const { url } = await getChannelPrompt();
      const tg = window.Telegram?.WebApp;
      if (tg) tg.openTelegramLink(url); else window.open(url, '_blank', 'noopener');
    } catch {
      setFailed(true);
    }
  }

  return (
    <div className="wl-codeinfo">
      <p>Код из поста в канале клуба. Выходит раз в 3 дня и действует 24 часа.</p>
      <p>Вводится в боте, кнопка «Код дня».</p>
      <p>Для вывода нужно {need} за последние 30 дней.</p>
      <button type="button" className="wl-btn wl-btn-gold" onClick={openChannel}>Открыть канал</button>
      {failed && <div className="wl-error">Не удалось открыть канал. Попробуй ещё раз.</div>}
    </div>
  );
}
