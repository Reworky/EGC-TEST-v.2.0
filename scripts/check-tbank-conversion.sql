-- Кто из игроков сделал конверсию LeadGid «Т-Банк кредитная карта» (оффер 5642, конверсия 4667733041, 29.11.2026 22:44:33, 3 933 ₽, «На проверке»). Только чтение.
-- Запуск: cd /root/gamebot && git pull && bash scripts/run-sql.sh scripts/check-tbank-conversion.sql
-- 1) Постбеки, которые дошли до бота (последние 20). Если в строке есть игрок - это он: номер заявки пришёл в SubID 4.
SELECT c.id, c.created_at, c.offer_id, c.status, c.payout, c.external_id, c.submission_id,
       u.telegram_id, u.telegram_username, u.nickname, q.game_name, c.raw
FROM leadgid_conversions c
LEFT JOIN quest_submissions s ON s.id = c.submission_id
LEFT JOIN quests q ON q.id = s.quest_id
LEFT JOIN app_users u ON u.id = s.user_id
ORDER BY c.created_at DESC LIMIT 20;
-- 2) Запасной вариант: все, кто брал квест кредитной карты Т-Банка (кандидаты, если метки в постбеке нет).
SELECT u.telegram_id, u.telegram_username, u.nickname, u.traffic_source_code AS source, s.id AS submission, s.status,
       s.mission_step AS step, s.created_at AS taken_at, s.card_activated_on AS activated_on, s.purchase_reported_on AS purchase_on, s.updated_at
FROM quest_submissions s JOIN quests q ON q.id = s.quest_id JOIN app_users u ON u.id = s.user_id
WHERE q.game_name = 'Т-Банк кредитная карта'
ORDER BY s.created_at;
