import { useState } from 'react';
import { flyerOpened, flyerCheck } from '../../api/client';
import { rub } from '../../utils/rub';

// «Задания партнёров» (Flyer) на главном экране спонсоров: открыть задания и проверить награды.
// Карточки нет, пока на сервере не задан ключ Flyer (бэкенд отдаёт enabled=false).
// status приходит от экрана спонсоров (запрашивается вместе с разделами и хранится на телефоне), чтобы карточка появлялась сразу, а не после отдельного запроса.
export default function FlyerCard({ status }) {
  const [checking, setChecking] = useState(false);
  const [result, setResult] = useState(null);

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

  return <FlyerCardView limitOnly={status.limitOnly} checking={checking} result={result} onOpen={open} onCheck={check} />;
}

// Чистое представление карточки (без запросов): так её можно показать отдельно от бэкенда
export function FlyerCardView({ limitOnly, checking, result, onOpen, onCheck }) {
  return (
    <div className="sp-cats" style={{ marginTop: 10 }}>
      <div className="sp-cat sp-flyer">
        <img src="/sponsored/flyer.webp" alt="Задания партнёров" />
        <div className="sp-cat-info">
          <span className="sp-cat-text">
            <b className="sp-cat-title">Задания партнёров</b>
            <span className="sp-cat-left">за каждое выполненное задание {limitOnly ? 'растёт лимит на вывод' : 'деньги на баланс'}</span>
          </span>
        </div>
        <div className="sp-flyer-actions">
          <button type="button" className="sp-flyer-btn main" onClick={onOpen}>Открыть задания</button>
          <button type="button" className="sp-flyer-btn" onClick={onCheck} disabled={checking}>{checking ? 'Проверяю…' : 'Проверить награды'}</button>
        </div>
        <FlyerResult limitOnly={limitOnly} checking={checking} result={result} />
      </div>
    </div>
  );
}

const plural = (n, one, few, many) => {
  const m10 = n % 10, m100 = n % 100;
  if (m100 >= 11 && m100 <= 14) return many;
  if (m10 === 1) return one;
  if (m10 >= 2 && m10 <= 4) return few;
  return many;
};

/** Результат проверки наград: графика вместо сухого текста (07.12.2026). Состояния: проверка, награда, пусто, ошибка. */
export function FlyerResult({ limitOnly, checking, result }) {
  if (checking) {
    return (
      <div className="fl-res fl-res-wait" role="status">
        <span className="fl-ring fl-spin"><svg viewBox="0 0 24 24" width="26" height="26"><path d="M12 3a9 9 0 1 0 9 9" fill="none" stroke="currentColor" strokeWidth="2.4" strokeLinecap="round" /></svg></span>
        <div className="fl-title">Проверяю</div>
      </div>
    );
  }
  if (!result) return null;
  if (result.error) {
    return (
      <div className="fl-res fl-res-err" role="alert">
        <span className="fl-ring"><svg viewBox="0 0 24 24" width="26" height="26"><path d="M12 7v6m0 3.5v.01" fill="none" stroke="currentColor" strokeWidth="2.6" strokeLinecap="round" /></svg></span>
        <div className="fl-title">Не получилось проверить</div>
        <div className="fl-sub">Нажми ещё раз</div>
      </div>
    );
  }
  if (result.count > 0) {
    return (
      <div className="fl-res fl-res-win" role="status">
        <span className="fl-spark s1" /><span className="fl-spark s2" /><span className="fl-spark s3" />
        <span className="fl-coin"><svg viewBox="0 0 24 24" width="30" height="30"><path d="M9 6h4.2a3.4 3.4 0 0 1 0 6.8H9m0-6.8V19m0-3.2h5.5M9 12.8h4.2" fill="none" stroke="#5a3200" strokeWidth="2.2" strokeLinecap="round" strokeLinejoin="round" /></svg></span>
        <div className="fl-amount">+{rub(result.units)}</div>
        <div className="fl-sub">{limitOnly ? 'к лимиту вывода ' : ''}за {result.count} {plural(result.count, 'задание', 'задания', 'заданий')}</div>
        {result.time && <div className="fl-time">Проверено в {result.time.slice(0, 5)}</div>}
      </div>
    );
  }
  return (
    <div className="fl-res fl-res-none" role="status">
      <span className="fl-ring"><svg viewBox="0 0 24 24" width="26" height="26"><path d="M7 3h10M7 21h10M8 3c0 5 8 5 8 9s-8 4-8 9M16 3c0 5-8 5-8 9s8 4 8 9" fill="none" stroke="currentColor" strokeWidth="1.9" strokeLinecap="round" strokeLinejoin="round" /></svg></span>
      <div className="fl-title">Новых наград пока нет</div>
      <div className="fl-sub">Подписки на каналы засчитываются через сутки.</div>
      {result.time && <div className="fl-time">Проверено в {result.time.slice(0, 5)}</div>}
    </div>
  );
}
