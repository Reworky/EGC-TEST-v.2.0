import { useEffect, useState } from 'react';
import { getFlyerStatus, flyerOpened, flyerCheck } from '../../api/client';
import { rub } from '../../utils/rub';

// «Задания партнёров» (Flyer) на главном экране спонсоров: открыть задания и проверить награды.
// Карточки нет, пока на сервере не задан ключ Flyer (бэкенд отдаёт enabled=false).
export default function FlyerCard() {
  const [status, setStatus] = useState(null);
  const [checking, setChecking] = useState(false);
  const [result, setResult] = useState(null);

  useEffect(() => {
    let alive = true;
    getFlyerStatus().then(s => { if (alive) setStatus(s); }).catch(() => {});
    return () => { alive = false; };
  }, []);

  if (!status?.enabled) return null;

  function open() {
    flyerOpened().catch(() => {});
    const tg = window.Telegram?.WebApp;
    if (tg) tg.openTelegramLink(status.url); else window.open(status.url, '_blank', 'noopener');
  }

  async function check() {
    setChecking(true);
    try {
      const r = await flyerCheck();
      const time = new Date().toLocaleTimeString('ru-RU', { hour: '2-digit', minute: '2-digit', second: '2-digit' });
      setResult({ time, count: r.count, units: r.units });
    } catch {
      setResult({ time: null, error: true });
    } finally {
      setChecking(false);
    }
  }

  return <FlyerCardView checking={checking} result={result} onOpen={open} onCheck={check} />;
}

// Чистое представление карточки (без запросов): так её можно показать отдельно от бэкенда
export function FlyerCardView({ checking, result, onOpen, onCheck }) {
  return (
    <div className="sp-cats" style={{ marginTop: 10 }}>
      <div className="sp-cat sp-flyer">
        <img src="/sponsored/flyer.jpg" alt="Задания партнёров" loading="lazy" />
        <div className="sp-cat-info">
          <span className="sp-cat-text">
            <b className="sp-cat-title">Задания партнёров</b>
            <span className="sp-cat-left">за каждое выполненное задание деньги на баланс</span>
          </span>
        </div>
        <div className="sp-flyer-actions">
          <button type="button" className="sp-flyer-btn main" onClick={onOpen}>Открыть задания</button>
          <button type="button" className="sp-flyer-btn" onClick={onCheck} disabled={checking}>{checking ? 'Проверяю…' : 'Проверить награды'}</button>
        </div>
        {result && (
          <div className="sp-flyer-result">
            {result.error ? 'Не получилось проверить, попробуй ещё раз.'
              : <>🔄 Проверено в {result.time}<br />{result.count > 0 ? <b>+{rub(result.units)} за {result.count} {result.count === 1 ? 'задание' : 'задания'}</b> : 'Новых выполненных заданий пока нет. Подписки на каналы засчитываются через сутки.'}</>}
          </div>
        )}
      </div>
    </div>
  );
}
