/** Заготовки вместо надписи «Загрузка...»: tiles - сетка в две колонки, иначе список карточек. */
export default function Skeleton({ tiles = false, count = tiles ? 6 : 4 }) {
  return (
    <div className={tiles ? 'sk-grid' : 'sk-list'} aria-label="Загрузка">
      {Array.from({ length: count }, (_, i) => <div key={i} className={tiles ? 'sk sk-tile' : 'sk sk-row'} />)}
    </div>
  );
}

/** Обновить не удалось: объяснение и повтор. */
export function LoadFailed({ text = 'Не удалось обновить.', onRetry }) {
  return (
    <div className="sk-failed">
      <span>{text}</span>
      <button type="button" onClick={onRetry}>Повторить</button>
    </div>
  );
}
