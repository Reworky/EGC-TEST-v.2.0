-- Доходили ли до бота постбеки партнёрских сетей. Только чтение.
-- Запуск: cd /root/gamebot && git pull && bash scripts/run-sql.sh scripts/check-postbacks.sql
-- 1) Банковские квесты: постбеки LeadGid, которые бот принял (по офферам и статусам).
SELECT offer_id, status_norm, COUNT(*) AS cnt, MIN(created_at) AS first_at, MAX(created_at) AS last_at
FROM leadgid_conversions
GROUP BY offer_id, status_norm
ORDER BY last_at DESC;
-- 2) Игровые и другие партнёрские квесты с автозачётом: сколько заявок одобрено по каждой сети.
--    Одобрение здесь - постбек сети или ручное начисление админом (например /wowpay).
SELECT q.external_network AS network, q.title, s.status, COUNT(*) AS cnt, MAX(s.updated_at) AS last_at
FROM quest_submissions s JOIN quests q ON q.id = s.quest_id
WHERE q.external_auto_approve = TRUE
GROUP BY q.external_network, q.title, s.status
ORDER BY network, q.title, s.status;
