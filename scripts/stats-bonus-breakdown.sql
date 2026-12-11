-- Только чтение. Из чего состоит строка BONUS в начислениях EXC за 30 дней (игровой баланс).
-- Запуск на сервере: cd /root/gamebot && git pull && bash scripts/run-sql.sh scripts/stats-bonus-breakdown.sql
-- Описание режется до двоеточия, чтобы одинаковые начисления складывались в одну строку.
SELECT CASE WHEN LOCATE(':', description) > 0 THEN LEFT(description, LOCATE(':', description) - 1) ELSE description END AS source,
       SUM(amount) AS exc, COUNT(*) AS cnt, COUNT(DISTINCT user_id) AS players
FROM exc_transactions
WHERE type = 'BONUS' AND amount > 0 AND sponsor = FALSE AND created_at >= DATEADD('DAY', -30, CURRENT_TIMESTAMP)
GROUP BY CASE WHEN LOCATE(':', description) > 0 THEN LEFT(description, LOCATE(':', description) - 1) ELSE description END
ORDER BY exc DESC
LIMIT 25;
