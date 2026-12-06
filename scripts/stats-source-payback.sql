-- Только чтение. Окупаемость по источникам трафика: кто пришёл, что вывел (выплаты) и что принёс (доход из базы), плюс потрачено на рекламу.
-- Запуск на сервере: cd /root/gamebot && git pull && bash scripts/run-sql.sh scripts/stats-source-payback.sql
-- Выплаты = одобренные заявки на вывод (категория «Вывод»), рубли = fixed_rub_value; у Stars и старых заявок может быть 0, тогда смотри EXC.
-- Доход из базы = выплаты LeadGid по конверсиям (leadgid_conversions.payout) и число одобренных спонсорских квестов.
-- Реклама внутри мини-аппа (AdsGram), Subgram, Flyer и посты в базе не хранятся - их выручку добавьте вручную из кабинетов.
-- Когорта = игроки, пришедшие за последние 90 дней, по метке источника (traffic_source_code); без метки = «без метки».

-- 1) По источникам: сколько пришло, сколько живы, сколько вывели и сколько потрачено на закуп.
SELECT COALESCE(u.traffic_source_code, 'без метки') AS source,
       COUNT(*) AS users,
       SUM(CASE WHEN u.last_activity_date >= DATEADD('DAY', -30, CURRENT_DATE) THEN 1 ELSE 0 END) AS active_30d,
       SUM(CASE WHEN EXISTS (SELECT 1 FROM quest_submissions s JOIN quests q ON q.id = s.quest_id
                             WHERE s.user_id = u.id AND s.status = 'APPROVED' AND (q.sponsored = TRUE OR q.external_auto_approve = TRUE)) THEN 1 ELSE 0 END) AS did_sponsored,
       SUM(CASE WHEN EXISTS (SELECT 1 FROM reward_requests r JOIN reward_items i ON i.id = r.reward_id
                             WHERE r.user_id = u.id AND i.category = 'Вывод' AND r.status = 'APPROVED') THEN 1 ELSE 0 END) AS withdrew,
       COALESCE((SELECT SUM(w.rub) FROM (SELECT r.user_id, COALESCE(r.fixed_rub_value, 0) AS rub
                                         FROM reward_requests r JOIN reward_items i ON i.id = r.reward_id
                                         WHERE i.category = 'Вывод' AND r.status = 'APPROVED') w
                 JOIN app_users u2 ON u2.id = w.user_id
                 WHERE COALESCE(u2.traffic_source_code, 'без метки') = COALESCE(u.traffic_source_code, 'без метки')
                   AND u2.created_at >= DATEADD('DAY', -90, CURRENT_TIMESTAMP)), 0) AS paid_out_rub,
       COALESCE((SELECT SUM(t.amount_rub) FROM traffic_spend_entries t
                 WHERE t.source_code = u.traffic_source_code), 0) AS ad_spend_rub
FROM app_users u
WHERE u.created_at >= DATEADD('DAY', -90, CURRENT_TIMESTAMP)
GROUP BY COALESCE(u.traffic_source_code, 'без метки'), u.traffic_source_code
ORDER BY users DESC;

-- 2) Доход LeadGid по тем же источникам (по статусам, как пришло в постбеке).
SELECT COALESCE(u.traffic_source_code, 'без метки') AS source, c.status_norm, COUNT(*) AS conversions,
       SUM(CASE WHEN c.payout REGEXP '^[0-9]+([.][0-9]+)?$' THEN CAST(c.payout AS DECIMAL(12,2)) ELSE 0 END) AS payout_sum
FROM leadgid_conversions c
JOIN quest_submissions s ON s.id = c.submission_id
JOIN app_users u ON u.id = s.user_id
GROUP BY COALESCE(u.traffic_source_code, 'без метки'), c.status_norm
ORDER BY source, c.status_norm;

-- 3) Итого за 90 дней: выплачено игрокам в рублях и по способам (для сверки с выручкой из кабинетов).
SELECT CASE WHEN i.purchase_group = 'telegram_stars' THEN 'звёзды'
            WHEN r.payout_details LIKE 'TON%' OR r.payout_details LIKE 'USDT%' THEN 'крипта'
            ELSE 'рубли' END AS method,
       COUNT(*) AS requests, COUNT(DISTINCT r.user_id) AS players,
       SUM(COALESCE(r.paid_price_coins, i.price_coins)) AS exc, SUM(COALESCE(r.fixed_rub_value, 0)) AS rub
FROM reward_requests r JOIN reward_items i ON i.id = r.reward_id
WHERE i.category = 'Вывод' AND r.status = 'APPROVED' AND COALESCE(r.paid_at, r.created_at) >= DATEADD('DAY', -90, CURRENT_TIMESTAMP)
GROUP BY 1 ORDER BY exc DESC;
