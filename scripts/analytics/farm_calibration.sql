-- Калибровка курса и наград под схему «фарм игровых квестов + вывод на карту партнёра» (20.12.2026). ТОЛЬКО ЧТЕНИЕ, ничего не меняет.
-- Запуск: cd /root/gamebot && git pull origin main && bash scripts/run-sql.sh scripts/analytics/farm_calibration.sql
-- «Игровые квесты» здесь: не спонсорские, без внешнего оффера, не UGC. Завершение квеста = updated_at одобренной заявки.

-- 1. Сколько игроков и квестов за 7 и 30 дней, сколько EXC выдано
SELECT '7 дней' AS period, COUNT(*) AS approved_quests, COUNT(DISTINCT qs.user_id) AS users,
       COALESCE(SUM(qs.awarded_coins), 0) AS exc_issued
FROM quest_submissions qs JOIN quests q ON q.id = qs.quest_id
WHERE qs.status = 'APPROVED' AND qs.updated_at >= DATEADD('DAY', -7, CURRENT_TIMESTAMP)
  AND q.sponsored = FALSE AND q.external_offer_id IS NULL AND q.game_name <> 'UGC'
UNION ALL
SELECT '30 дней', COUNT(*), COUNT(DISTINCT qs.user_id), COALESCE(SUM(qs.awarded_coins), 0)
FROM quest_submissions qs JOIN quests q ON q.id = qs.quest_id
WHERE qs.status = 'APPROVED' AND qs.updated_at >= DATEADD('DAY', -30, CURRENT_TIMESTAMP)
  AND q.sponsored = FALSE AND q.external_offer_id IS NULL AND q.game_name <> 'UGC';

-- 2. По играм за 30 дней: сколько выполнено, игроков, средняя и медианная награда за квест
SELECT q.game_name, COUNT(*) AS approved_quests, COUNT(DISTINCT qs.user_id) AS users,
       ROUND(AVG(qs.awarded_coins)) AS avg_exc,
       PERCENTILE_CONT(0.5) WITHIN GROUP (ORDER BY qs.awarded_coins) AS median_exc
FROM quest_submissions qs JOIN quests q ON q.id = qs.quest_id
WHERE qs.status = 'APPROVED' AND qs.updated_at >= DATEADD('DAY', -30, CURRENT_TIMESTAMP)
  AND q.sponsored = FALSE AND q.external_offer_id IS NULL AND q.game_name <> 'UGC'
GROUP BY q.game_name ORDER BY approved_quests DESC;

-- 3. Игровой день: сколько квестов и EXC игрок закрывает за один активный день (за 30 дней)
SELECT COUNT(*) AS player_days,
       ROUND(AVG(quests)) AS avg_quests, PERCENTILE_CONT(0.5) WITHIN GROUP (ORDER BY quests) AS p50_quests,
       PERCENTILE_CONT(0.9) WITHIN GROUP (ORDER BY quests) AS p90_quests, MAX(quests) AS max_quests,
       ROUND(AVG(exc)) AS avg_exc, PERCENTILE_CONT(0.5) WITHIN GROUP (ORDER BY exc) AS p50_exc,
       PERCENTILE_CONT(0.9) WITHIN GROUP (ORDER BY exc) AS p90_exc, MAX(exc) AS max_exc
FROM (SELECT qs.user_id, CAST(qs.updated_at AS DATE) AS d, COUNT(*) AS quests, SUM(qs.awarded_coins) AS exc
      FROM quest_submissions qs JOIN quests q ON q.id = qs.quest_id
      WHERE qs.status = 'APPROVED' AND qs.updated_at >= DATEADD('DAY', -30, CURRENT_TIMESTAMP)
        AND q.sponsored = FALSE AND q.external_offer_id IS NULL AND q.game_name <> 'UGC'
      GROUP BY qs.user_id, CAST(qs.updated_at AS DATE)) t;

-- 4. Месяц игрока: сколько EXC нафармил за 30 дней каждый, у кого было 3+ квестов (медиана, p75, p90, максимум) и сколько таких игроков
SELECT COUNT(*) AS players,
       PERCENTILE_CONT(0.5) WITHIN GROUP (ORDER BY exc) AS p50_exc_30d,
       PERCENTILE_CONT(0.75) WITHIN GROUP (ORDER BY exc) AS p75_exc_30d,
       PERCENTILE_CONT(0.9) WITHIN GROUP (ORDER BY exc) AS p90_exc_30d,
       MAX(exc) AS max_exc_30d,
       PERCENTILE_CONT(0.5) WITHIN GROUP (ORDER BY active_days) AS p50_active_days
FROM (SELECT qs.user_id, SUM(qs.awarded_coins) AS exc, COUNT(DISTINCT CAST(qs.updated_at AS DATE)) AS active_days
      FROM quest_submissions qs JOIN quests q ON q.id = qs.quest_id
      WHERE qs.status = 'APPROVED' AND qs.updated_at >= DATEADD('DAY', -30, CURRENT_TIMESTAMP)
        AND q.sponsored = FALSE AND q.external_offer_id IS NULL AND q.game_name <> 'UGC'
      GROUP BY qs.user_id HAVING COUNT(*) >= 3) t;

-- 5. Тренд по неделям: сколько EXC выдавали за игровые квесты последние 8 недель
SELECT DATEDIFF('WEEK', qs.updated_at, CURRENT_TIMESTAMP) AS weeks_ago, COUNT(*) AS approved_quests,
       COUNT(DISTINCT qs.user_id) AS users, COALESCE(SUM(qs.awarded_coins), 0) AS exc_issued
FROM quest_submissions qs JOIN quests q ON q.id = qs.quest_id
WHERE qs.status = 'APPROVED' AND qs.updated_at >= DATEADD('WEEK', -8, CURRENT_TIMESTAMP)
  AND q.sponsored = FALSE AND q.external_offer_id IS NULL AND q.game_name <> 'UGC'
GROUP BY DATEDIFF('WEEK', qs.updated_at, CURRENT_TIMESTAMP) ORDER BY weeks_ago;

-- 6. Накопленные балансы у тех, кто фармил за 30 дней: EXC и рубли (спонсорский баланс, 100 единиц = 1 ₽)
SELECT COUNT(*) AS players,
       PERCENTILE_CONT(0.5) WITHIN GROUP (ORDER BY u.coins) AS p50_coins,
       PERCENTILE_CONT(0.9) WITHIN GROUP (ORDER BY u.coins) AS p90_coins, MAX(u.coins) AS max_coins,
       SUM(u.coins) AS total_coins,
       PERCENTILE_CONT(0.5) WITHIN GROUP (ORDER BY u.sponsor_coins) AS p50_sponsor_units,
       PERCENTILE_CONT(0.9) WITHIN GROUP (ORDER BY u.sponsor_coins) AS p90_sponsor_units, SUM(u.sponsor_coins) AS total_sponsor_units
FROM app_users u
WHERE u.id IN (SELECT qs.user_id FROM quest_submissions qs JOIN quests q ON q.id = qs.quest_id
               WHERE qs.status = 'APPROVED' AND qs.updated_at >= DATEADD('DAY', -30, CURRENT_TIMESTAMP)
                 AND q.sponsored = FALSE AND q.external_offer_id IS NULL AND q.game_name <> 'UGC');

-- 7. Что игроки реально выводили и обменивали за 30 дней (EXC по модулю): сколько операций, людей и сумма
SELECT t.type, COUNT(*) AS operations, COUNT(DISTINCT t.user_id) AS users, SUM(ABS(t.amount)) AS total_abs_amount,
       PERCENTILE_CONT(0.5) WITHIN GROUP (ORDER BY ABS(t.amount)) AS p50_amount
FROM exc_transactions t
WHERE t.type IN ('WITHDRAWAL', 'CONVERT') AND t.created_at >= DATEADD('DAY', -30, CURRENT_TIMESTAMP)
GROUP BY t.type;

-- 8. Какие награды сейчас у активных игровых квестов: мин / средняя / макс по играм
SELECT q.game_name, COUNT(*) AS active_quests, MIN(q.reward_coins) AS min_exc,
       ROUND(AVG(q.reward_coins)) AS avg_exc, MAX(q.reward_coins) AS max_exc
FROM quests q
WHERE q.active = TRUE AND q.sponsored = FALSE AND q.external_offer_id IS NULL AND q.game_name <> 'UGC'
GROUP BY q.game_name ORDER BY active_quests DESC;
