-- Только чтение. Топ самых посещаемых разделов бота по базе.
-- Запуск на сервере: cd /root/gamebot && git pull && bash scripts/run-sql.sh scripts/stats-top-sections.sql
-- Важно: в базе нет полного журнала нажатий. Есть три источника, у каждого свои границы - они указаны над запросом.

-- 1) Разделы главного меню (funnel_events, шаги m_*): сколько РАЗНЫХ игроков хоть раз открыли раздел.
--    Пишется с 06.12.2026 по всем игрокам; повторные заходы одного игрока не считаются.
SELECT SUBSTRING(step, 3) AS section, COUNT(DISTINCT telegram_id) AS players, MIN(created_at) AS first_seen, MAX(created_at) AS last_seen
FROM funnel_events
WHERE step LIKE 'm\_%' ESCAPE '\'
GROUP BY step
ORDER BY players DESC;

-- 2) Все нажатия кнопок (click_events): какие кнопки жмут чаще. Журнал ведётся ТОЛЬКО по игрокам с меткой источника трафика
--    и только в первые 30 дней после их прихода, то есть это новички из рекламы, а не вся база.
SELECT label, COUNT(DISTINCT telegram_id) AS players, COUNT(*) AS presses
FROM click_events
GROUP BY label
ORDER BY presses DESC
LIMIT 40;

-- 3) Фактические действия за 30 дней по всей базе (замена журналу, если шагов меню пока мало): сколько игроков и сколько раз.
SELECT 'игровые квесты (заявки)' AS action, COUNT(DISTINCT s.user_id) AS players, COUNT(*) AS times
FROM quest_submissions s JOIN quests q ON q.id = s.quest_id
WHERE s.created_at >= DATEADD('DAY', -30, CURRENT_TIMESTAMP) AND s.status <> 'DRAFT'
  AND COALESCE(q.sponsored, FALSE) = FALSE AND COALESCE(q.external_auto_approve, FALSE) = FALSE
UNION ALL
SELECT 'спонсорские квесты (заявки)', COUNT(DISTINCT s.user_id), COUNT(*)
FROM quest_submissions s JOIN quests q ON q.id = s.quest_id
WHERE s.created_at >= DATEADD('DAY', -30, CURRENT_TIMESTAMP) AND s.status <> 'DRAFT'
  AND (q.sponsored = TRUE OR q.external_auto_approve = TRUE)
UNION ALL
SELECT 'магазин (заказы)', COUNT(DISTINCT r.user_id), COUNT(*)
FROM reward_requests r JOIN reward_items i ON i.id = r.reward_id
WHERE r.created_at >= DATEADD('DAY', -30, CURRENT_TIMESTAMP) AND i.category <> 'Вывод'
UNION ALL
SELECT 'вывод (заявки)', COUNT(DISTINCT r.user_id), COUNT(*)
FROM reward_requests r JOIN reward_items i ON i.id = r.reward_id
WHERE r.created_at >= DATEADD('DAY', -30, CURRENT_TIMESTAMP) AND i.category = 'Вывод' AND r.status <> 'CANCELLED'
UNION ALL
SELECT 'донат за деньги (гемы, пропуски)', COUNT(DISTINCT g.user_id), COUNT(*)
FROM gem_purchase_requests g
WHERE g.created_at >= DATEADD('DAY', -30, CURRENT_TIMESTAMP)
ORDER BY players DESC;
