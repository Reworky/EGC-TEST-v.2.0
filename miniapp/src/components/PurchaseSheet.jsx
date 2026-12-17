import { rub } from '../utils/rub';
import { useRef, useState } from 'react';
import { createPortal } from 'react-dom';
import { useTelegramBack } from '../hooks/useTelegramBack';
import { errorText } from '../utils/errorText';
import Shortfall from './shop/Shortfall';
import SheetBalance from './shop/SheetBalance';
import '../pages/ShopPage.css';

const fmt = n => n.toLocaleString('ru-RU');

/**
 * Единое окно покупки магазина: картинка, цена, при необходимости поле, подтверждение кнопкой с ценой и результат.
 * Само окно - шаг подтверждения: в списках ничего не списывается одним нажатием.
 * onBuy(userData, sponsor) возвращает ответ сервера {success, message}.
 */
export default function PurchaseSheet({
  image, title, subtitle, priceText, input, warning, note, sponsorPrice = 0, buyLabel,
  disabledLabel, pending = false, balance, cost, noAnswerText, onBuy, onSuccess, onClose, children, footer, rubleMode = false,
}) {
  const [value, setValue] = useState(input?.initial || '');
  const [busy, setBusy] = useState(false);
  const [result, setResult] = useState(null);
  const done = !!result?.success;
  // состояние busy обновляется только после перерисовки: второе мгновенное нажатие отсекаем сразу, иначе уйдут две покупки
  const sending = useRef(false);

  const close = () => { if (!busy) onClose(); };
  // не хватает EXC: судим только по свежим данным. Поле и предупреждение нужны, лишь если остаётся оплата EXCASH
  const short = !pending && !disabledLabel && balance != null && cost > balance;
  // rubleMode (17.12.2026): цена, cost и balance в рублях, платим всегда с рублёвого баланса, EXC в окне нет
  const canPay = !disabledLabel && (!short || (!rubleMode && sponsorPrice > 0));
  useTelegramBack(true, close);

  async function buy(sponsor) {
    if (sending.current) return;
    if (input && !value.trim()) {
      setResult({ success: false, message: input.emptyMessage || 'Заполни поле выше.' });
      return;
    }
    sending.current = true;
    setBusy(true);
    setResult(null);
    try {
      const res = await onBuy(input ? value.trim() : null, sponsor);
      setResult(res);
      if (res.success) onSuccess?.(input ? value.trim() : null);
    } catch (err) {
      setResult({ success: false, message: errorText(err, noAnswerText) });
    } finally {
      sending.current = false;
      setBusy(false);
    }
  }

  return createPortal(
    <div className="sheet-overlay" onClick={e => { e.stopPropagation(); close(); }}>
      <div className="sheet" onClick={e => e.stopPropagation()}>
        {image && <img className="sheet-image" src={image} alt="" onError={e => { e.currentTarget.style.display = 'none'; }} />}
        <div className="sheet-title">{title}</div>
        {subtitle && <div className="sheet-subtitle">{subtitle}</div>}
        {priceText && <div className="sheet-price">{priceText}</div>}

        {done ? (
          <>
            <div className="sheet-success">✅ {result.message}</div>
            {cost > 0 && <SheetBalance withRubles={sponsorPrice > 0} rublesOnly={rubleMode} done />}
          </>
        ) : (
          <>
            {children}
            {canPay && warning}
            {canPay && input && (
              <>
                <div className="sheet-label">{input.label}</div>
                <input className="quest-text-input" type={input.type || 'text'} inputMode={input.type === 'url' ? 'url' : undefined}
                  autoCapitalize="none" autoCorrect="off" value={value} placeholder={input.placeholder}
                  onChange={e => setValue(e.target.value)} />
                {input.hint && <p className="sheet-hint">{input.hint}</p>}
              </>
            )}
            {note && <div className="shop-status">{note}</div>}
            {/* окна без цены в EXC (отмена, звёзды) баланс не показывают */}
            {cost > 0 && (
              // при выключенной покупке и устаревшей цене (balance === null) «Останется» не считаем
              <SheetBalance cost={disabledLabel || balance === null ? null : cost} sponsorPrice={sponsorPrice} rublesOnly={rubleMode}
                withRubles={!disabledLabel && sponsorPrice > 0} fallback={balance ?? null} />
            )}
            {disabledLabel ? (
              <button className="quest-btn" disabled>{disabledLabel}</button>
            ) : (
              <>
                {short ? (
                  <>
                    {/* цена только в кнопке: когда не хватает EXC, кнопка остаётся на месте выключенной, иначе цену не увидеть */}
                    {!priceText && <button type="button" className="quest-btn" disabled>{buyLabel}</button>}
                    <Shortfall balance={balance} cost={cost} rubles={rubleMode} />
                  </>
                ) : (
                  <button className="quest-btn" disabled={busy || !!pending} onClick={() => buy(rubleMode)}>
                    {busy ? 'Секунду...' : pending ? (typeof pending === 'string' ? pending : 'Обновляем цену…') : buyLabel}
                  </button>
                )}
                {sponsorPrice > 0 && !rubleMode && (
                  <button className="quest-btn shop-btn-alt" disabled={busy || !!pending} onClick={() => buy(true)}>
                    {busy ? 'Секунду...' : `Оплатить рублями: ${rub(sponsorPrice)}`}
                  </button>
                )}
              </>
            )}
            {result && <div className="quest-message sheet-error">{result.message}</div>}
          </>
        )}
        {footer?.(result)}
        <button className="sheet-close" disabled={busy} onClick={close}>{done ? 'Готово' : 'Закрыть'}</button>
      </div>
    </div>,
    document.body,
  );
}
