-- Курс фонда сейчас: пул выплат, весь и «живой» долг EXC. Только чтение.
-- Запуск: cd /root/gamebot && git pull origin main && bash scripts/run-sql.sh scripts/analytics/health_ratio_now.sql

-- 1. Последние снимки курса
SELECT calculated_at, ratio, payout_pool_rub, total_debt_exc
FROM health_ratio_snapshots ORDER BY calculated_at DESC LIMIT 5;

-- 2. Живой долг (активные за 30 дней) - это знаменатель курса
SELECT COALESCE(SUM(coins), 0) AS active_debt_exc, COUNT(*) AS active_users
FROM app_users
WHERE last_activity_date >= DATEADD('DAY', -30, CURRENT_DATE)
   OR last_bot_activity_at >= DATEADD('DAY', -30, CURRENT_TIMESTAMP)
   OR last_mini_app_open_at >= DATEADD('DAY', -30, CURRENT_TIMESTAMP);

-- 3. Регистрации за 30 дней (сколько новичков в месяц)
SELECT COUNT(*) AS new_users_30d FROM app_users WHERE created_at >= DATEADD('DAY', -30, CURRENT_TIMESTAMP);
