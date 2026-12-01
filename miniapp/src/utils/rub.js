// Спонсорский баланс показываем рублями: в данных сервера 100 единиц = 1 ₽.
export function rub(units) {
  return `${(units / 100).toLocaleString('ru-RU', { maximumFractionDigits: 2 })} ₽`;
}

// Поле «сколько рублей вывести» -> единицы сервера (0, если введено не число).
export function rubToUnits(value) {
  const n = Number(String(value).replace(/\s/g, '').replace(',', '.'));
  return Number.isFinite(n) ? Math.round(n * 100) : 0;
}
