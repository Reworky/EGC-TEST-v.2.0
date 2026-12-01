import { useEffect, useRef } from 'react';

// Системная кнопка «Назад» Telegram для вложенных экранов и окон внутри одной страницы.
// Срабатывает тот обработчик, что открыт последним (окно поверх экрана); когда обработчиков не осталось, кнопка прячется.
const stack = [];
let bound = false;

function onBack() {
  stack[stack.length - 1]?.current?.();
}

function sync() {
  const button = window.Telegram?.WebApp?.BackButton;
  if (!button) return;
  if (!bound) { button.onClick(onBack); bound = true; }
  if (stack.length) button.show(); else button.hide();
}

export function useTelegramBack(active, handler) {
  const ref = useRef(handler);
  useEffect(() => { ref.current = handler; });
  useEffect(() => {
    if (!active) return undefined;
    stack.push(ref);
    sync();
    return () => {
      const i = stack.indexOf(ref);
      if (i >= 0) stack.splice(i, 1);
      sync();
    };
  }, [active]);
}
