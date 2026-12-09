-- Откуда у игрока EXC на крупный вывод (только чтение). Игрок: telegram_id 1459489472 (@Makarek1802, заявка В-560).
-- Запуск на сервере: cd /root/gamebot && git pull && bash scripts/run-sql.sh scripts/check-withdrawal-source-player.sql

-- 1) Состояние: баланс, XP (базовый лимит: 5000+ = 50 000; 15000+ = 80 000; Pass +10 000), разовый запас, счётчики месяца.
SELECT xp, coins AS balance_now, egc_pass_active_until, partner_withdrawal_allowance_exc AS partner_allowance,
       monthly_withdrawn_exc, monthly_shop_spent_exc, withdrawal_month
FROM app_users WHERE telegram_id = 1459489472;

-- 2) Все операции EXC по типам за всё время.
SELECT t.type, COUNT(*) AS cnt, SUM(t.amount) AS total, MAX(t.amount) AS max_one, MIN(t.created_at) AS first_at, MAX(t.created_at) AS last_at
FROM exc_transactions t JOIN app_users u ON u.id = t.user_id
WHERE u.telegram_id = 1459489472 AND t.sponsor = FALSE
GROUP BY t.type ORDER BY total DESC;

-- 3) 30 самых крупных начислений.
SELECT t.created_at, t.type, t.amount, t.description
FROM exc_transactions t JOIN app_users u ON u.id = t.user_id
WHERE u.telegram_id = 1459489472 AND t.sponsor = FALSE AND t.amount > 0
ORDER BY t.amount DESC LIMIT 30;

-- 4) Сверка: сумма журнала и расхождения "баланс после" между соседними операциями (скачок = начисление мимо журнала).
SELECT SUM(t.amount) AS journal_sum
FROM exc_transactions t JOIN app_users u ON u.id = t.user_id
WHERE u.telegram_id = 1459489472 AND t.sponsor = FALSE;

SELECT * FROM (
  SELECT t.id, t.created_at, t.type, t.amount, t.balance_after,
         t.balance_after - t.amount - LAG(t.balance_after) OVER (ORDER BY t.id) AS gap, t.description
  FROM exc_transactions t JOIN app_users u ON u.id = t.user_id
  WHERE u.telegram_id = 1459489472 AND t.sponsor = FALSE
) x WHERE x.gap <> 0 ORDER BY x.id DESC LIMIT 20;

-- 5) Квесты, за которые платили: сколько раз каждый и на какую сумму.
SELECT q.title, COUNT(*) AS times, SUM(s.awarded_coins) AS total, MIN(s.updated_at) AS first_at, MAX(s.updated_at) AS last_at
FROM quest_submissions s JOIN quests q ON q.id = s.quest_id JOIN app_users u ON u.id = s.user_id
WHERE u.telegram_id = 1459489472 AND s.awarded_coins > 0
GROUP BY q.title ORDER BY total DESC LIMIT 30;

-- 6) Прошлые выводы.
SELECT rr.display_id, ri.title, rr.status, rr.paid_price_coins, rr.created_at
FROM reward_requests rr JOIN reward_items ri ON ri.id = rr.reward_id JOIN app_users u ON u.id = rr.user_id
WHERE u.telegram_id = 1459489472 AND ri.category = 'Вывод' ORDER BY rr.created_at DESC LIMIT 15;

-- 7) Приглашённые им игроки (проверка накрутки рефералов).
SELECT COUNT(*) AS invited, COUNT(CASE WHEN r.xp > 0 THEN 1 END) AS with_xp, COUNT(CASE WHEN r.xp >= 300 THEN 1 END) AS xp_300_plus
FROM app_users r WHERE r.referred_by_telegram_id = 1459489472;
