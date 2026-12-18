-- Почему у игрока вывод выше лимита ранга (только чтение). Игрок: telegram_id 5092282751 (@Manerka2, заявка В-571).
-- Запуск на сервере: cd /root/gamebot && git pull && bash scripts/run-sql.sh scripts/check-withdrawal-limit-over-player.sql

-- 1) Состояние: XP (25 000 = ранг 1000-4999), разовый запас (после заявки уже частично списан), счётчики месяца, Pass.
SELECT xp, coins, sponsor_coins, egc_pass_active_until, partner_withdrawal_allowance_exc AS allowance_left,
       monthly_withdrawn_exc, monthly_shop_spent_exc, withdrawal_month, withdrawal_year
FROM app_users WHERE telegram_id = 5092282751;

-- 2) Выводы за декабрь и ноябрь с датами.
SELECT rr.display_id, ri.title, rr.status, rr.paid_price_coins, rr.created_at
FROM reward_requests rr JOIN reward_items ri ON ri.id = rr.reward_id JOIN app_users u ON u.id = rr.user_id
WHERE u.telegram_id = 5092282751 AND ri.category = 'Вывод' ORDER BY rr.created_at DESC LIMIT 15;

-- 3) Операции вывода/обмена/бонусов за последние 40 дней: видно обмены (CONVERT) и ручные бонусы.
SELECT t.created_at, t.type, t.amount, t.sponsor, t.description
FROM exc_transactions t JOIN app_users u ON u.id = t.user_id
WHERE u.telegram_id = 5092282751 AND t.created_at > DATEADD('DAY', -40, CURRENT_TIMESTAMP)
  AND t.type IN ('WITHDRAWAL','CONVERT','BONUS','SHOP_BUY','SHOP_REFUND','CONFISCATE')
ORDER BY t.created_at DESC LIMIT 40;

-- 4) Коды дня за ноябрь: сколько поймал (бонус «Охоты за кодами» = разовый запас 7 000 EXC).
SELECT COUNT(*) AS codes_caught_november
FROM daily_code_claims c JOIN app_users u ON u.id = c.user_id
WHERE u.telegram_id = 5092282751 AND c.claim_date BETWEEN DATE '2026-11-01' AND DATE '2026-11-30';

-- 5) Бонусы партнёров и ручные начисления запаса (ОТП и т.п.) в журнале.
SELECT t.created_at, t.type, t.amount, t.description
FROM exc_transactions t JOIN app_users u ON u.id = t.user_id
WHERE u.telegram_id = 5092282751 AND (LOWER(t.description) LIKE '%парт%' OR LOWER(t.description) LIKE '%лимит%' OR LOWER(t.description) LIKE '%отп%')
ORDER BY t.created_at DESC LIMIT 15;
