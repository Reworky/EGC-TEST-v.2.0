import { createPortal } from 'react-dom';
import '../../pages/ShopPage.css';

/**
 * Карточка квеста в окне снизу. Нажатие мимо окна не закрывает: в нём может быть заполненный отчёт.
 * Системную «Назад» обрабатывает страница квестов (она же закрывает раскрытый квест).
 */
export default function QuestSheet({ onClose, children }) {
  return createPortal(
    // клики из портала всплывают по дереву React до карточки: гасим, чтобы она не закрывалась
    <div className="sheet-overlay q3-overlay" onClick={e => e.stopPropagation()}>
      <div className="sheet q3-sheet">
        <button type="button" className="q3-close" aria-label="Закрыть" onClick={onClose}>✕</button>
        {children}
        <button type="button" className="sheet-close" onClick={onClose}>Закрыть</button>
      </div>
    </div>,
    document.body,
  );
}
