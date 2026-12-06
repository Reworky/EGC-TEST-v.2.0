-- Только чтение. Те, кто регулярно выводит деньги: сколько из них берут и выполняют спонсорские квесты.
-- Запуск на сервере: cd /root/gamebot && git pull && bash scripts/run-sql.sh scripts/stats-withdrawers-sponsored.sql
-- Вывод = заявка в категории «Вывод» со статусом APPROVED. Окно - 6 последних месяцев.
-- Спонсорский квест = quests.sponsored = TRUE или external_auto_approve = TRUE (как в боте, findAllSponsored).
-- «Взял» = любая заявка кроме черновика и отмены; «выполнил» = APPROVED.

-- 1) Сводка по группам регулярности: выводил в 1 / 2 / 3+ разных месяцах из последних 6.
SELECT grp,
       COUNT(*) AS withdrawers,
       SUM(took) AS took_sponsored,
       SUM(done) AS done_sponsored,
       ROUND(100.0 * SUM(took) / COUNT(*), 1) AS took_pct,
       ROUND(100.0 * SUM(done) / COUNT(*), 1) AS done_pct
FROM (
  SELECT w.user_id,
         CASE WHEN w.months >= 3 THEN '3. выводит в 3+ месяцах (регулярно)' WHEN w.months = 2 THEN '2. в двух месяцах' ELSE '1. в одном месяце' END AS grp,
         CASE WHEN EXISTS (SELECT 1 FROM quest_submissions s JOIN quests q ON q.id = s.quest_id
                           WHERE s.user_id = w.user_id AND (q.sponsored = TRUE OR q.external_auto_approve = TRUE)
                             AND s.status NOT IN ('DRAFT', 'CANCELLED')) THEN 1 ELSE 0 END AS took,
         CASE WHEN EXISTS (SELECT 1 FROM quest_submissions s JOIN quests q ON q.id = s.quest_id
                           WHERE s.user_id = w.user_id AND (q.sponsored = TRUE OR q.external_auto_approve = TRUE)
                             AND s.status = 'APPROVED') THEN 1 ELSE 0 END AS done
  FROM (SELECT r.user_id, COUNT(DISTINCT FORMATDATETIME(r.created_at, 'yyyy-MM')) AS months
        FROM reward_requests r JOIN reward_items i ON i.id = r.reward_id
        WHERE i.category = 'Вывод' AND r.status = 'APPROVED' AND r.created_at >= DATEADD('MONTH', -6, CURRENT_TIMESTAMP)
        GROUP BY r.user_id) w
) t
GROUP BY grp ORDER BY grp;

-- 2) Только регулярные (3+ месяцев): сколько спонсорских квестов выполнено, по разделам-ключам игры/банк/прочее.
SELECT CASE WHEN n = 0 THEN '0' WHEN n = 1 THEN '1' WHEN n <= 3 THEN '2-3' WHEN n <= 10 THEN '4-10' ELSE '11+' END AS done_sponsored_quests,
       COUNT(*) AS withdrawers
FROM (
  SELECT w.user_id,
         (SELECT COUNT(DISTINCT s.quest_id) FROM quest_submissions s JOIN quests q ON q.id = s.quest_id
          WHERE s.user_id = w.user_id AND (q.sponsored = TRUE OR q.external_auto_approve = TRUE) AND s.status = 'APPROVED') AS n
  FROM (SELECT r.user_id
        FROM reward_requests r JOIN reward_items i ON i.id = r.reward_id
        WHERE i.category = 'Вывод' AND r.status = 'APPROVED' AND r.created_at >= DATEADD('MONTH', -6, CURRENT_TIMESTAMP)
        GROUP BY r.user_id HAVING COUNT(DISTINCT FORMATDATETIME(r.created_at, 'yyyy-MM')) >= 3) w
) t
GROUP BY 1 ORDER BY 1;

-- 3) Для сравнения: все игроки, кто выполнял игровые квесты за 6 месяцев, и доля из них со спонсорскими.
SELECT COUNT(DISTINCT s.user_id) AS players_with_game_quests,
       COUNT(DISTINCT CASE WHEN EXISTS (SELECT 1 FROM quest_submissions s2 JOIN quests q2 ON q2.id = s2.quest_id
                                        WHERE s2.user_id = s.user_id AND (q2.sponsored = TRUE OR q2.external_auto_approve = TRUE)
                                          AND s2.status = 'APPROVED') THEN s.user_id END) AS also_done_sponsored
FROM quest_submissions s JOIN quests q ON q.id = s.quest_id
WHERE s.status = 'APPROVED' AND COALESCE(q.sponsored, FALSE) = FALSE AND COALESCE(q.external_auto_approve, FALSE) = FALSE
  AND s.created_at >= DATEADD('MONTH', -6, CURRENT_TIMESTAMP);
