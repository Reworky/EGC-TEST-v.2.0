-- Партнёрские игры с афиши: закрылся ли квест и что получил игрок (только чтение).
-- Запуск на сервере: cd /root/gamebot && git pull && bash scripts/run-sql.sh scripts/check-partner-quest-payouts.sql

-- 1) Все заявки по партнёрским играм с 01.12: статус квеста и текущий лимит вывода игрока (withdraw_budget_units: 100 = 1 ₽).
SELECT u.telegram_id, q.game_name, s.status, s.created_at, s.updated_at, s.awarded_coins, u.withdraw_budget_units, q.active AS quest_active
FROM quest_submissions s JOIN quests q ON q.id = s.quest_id JOIN app_users u ON u.id = s.user_id
WHERE q.external_network = 'landing' AND s.updated_at >= TIMESTAMP '2026-12-01 00:00:00'
ORDER BY CASE WHEN s.status = 'APPROVED' THEN 0 ELSE 1 END, s.updated_at DESC;

-- 2) Кому вместо одного лимита награда за партнёрскую игру пришла деньгами на рублёвый баланс (до 25.12 это правило; после 25.12 здесь должно быть пусто).
SELECT u.telegram_id, t.created_at, t.type, t.amount, t.description, u.withdraw_budget_units
FROM exc_transactions t JOIN app_users u ON u.id = t.user_id
WHERE t.sponsor = TRUE AND t.amount > 0 AND t.created_at >= TIMESTAMP '2026-12-01 00:00:00'
  AND EXISTS (SELECT 1 FROM quests q WHERE q.external_network = 'landing' AND LOCATE(q.game_name, t.description) > 0)
ORDER BY t.created_at DESC;

-- 3) GTA5 RP: бот не принял 3 конверсии партнёра (квест выключен 14.12). Что у этих игроков в базе.
SELECT u.telegram_id, s.status, s.created_at, s.updated_at, u.withdraw_budget_units, u.sponsor_coins
FROM quest_submissions s JOIN quests q ON q.id = s.quest_id JOIN app_users u ON u.id = s.user_id
WHERE q.game_name = 'GTA5 RP' ORDER BY s.updated_at DESC;
