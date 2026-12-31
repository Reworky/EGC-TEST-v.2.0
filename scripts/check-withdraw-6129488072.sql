-- Проверка лимита и вывода игрока 6129488072 (заявка В-141). Только читает базу.
-- Запуск: cd /root/gamebot && git pull && bash scripts/run-sql.sh scripts/check-withdraw-6129488072.sql

-- 1. Итог по лимиту в рублях: остаток, потрачено заявками, всего когда-либо открыто
SELECT u.id, u.created_at, u.completed_quests, u.coins, u.stars_balance, u.withdrawal_frozen, u.blocked, u.referred_by_telegram_id,
  u.withdraw_budget_units / 100.0 AS limit_left_rub,
  (SELECT COALESCE(SUM(r.budget_spent_units), 0) / 100.0 FROM reward_requests r WHERE r.user_id = u.id AND r.status NOT IN ('REJECTED', 'CANCELLED')) AS limit_spent_rub,
  (u.withdraw_budget_units + (SELECT COALESCE(SUM(r.budget_spent_units), 0) FROM reward_requests r WHERE r.user_id = u.id AND r.status NOT IN ('REJECTED', 'CANCELLED'))) / 100.0 AS limit_total_rub
FROM app_users u WHERE u.telegram_id = 6129488072;

-- 2. Все заявки на вывод и покупки
SELECT r.display_id, r.status, r.created_at, r.paid_at, r.stars_spent, r.budget_spent_units / 100.0 AS limit_rub, r.gram_spent_units, r.payout_details
FROM reward_requests r JOIN app_users u ON u.id = r.user_id WHERE u.telegram_id = 6129488072 ORDER BY r.created_at;

-- 3. Квесты партнёров и банков (только они открывают лимит)
SELECT s.status, s.created_at, s.updated_at, s.bonus_paid_at, s.reviewed_by, q.game_name, q.title, q.reward_coins, q.external_network, q.external_offer_id
FROM quest_submissions s JOIN quests q ON q.id = s.quest_id JOIN app_users u ON u.id = s.user_id
WHERE u.telegram_id = 6129488072 AND (q.sponsored = TRUE OR q.external_auto_approve = TRUE OR s.bonus_paid_at IS NOT NULL) ORDER BY s.created_at;

-- 4. Что подтвердил или ещё держит партнёр
SELECT network, offer_key, title, amount_units / 100.0 AS rub, hold_state, created_at, resolved_at FROM partner_holds WHERE telegram_id = 6129488072 ORDER BY created_at;

-- 5. Оплаченные этапы партнёрских игр
SELECT s.setting_key, s.setting_value FROM app_settings s
WHERE s.setting_key LIKE 'gamestage.%' AND s.setting_key LIKE (SELECT '%.' || CAST(id AS VARCHAR) FROM app_users WHERE telegram_id = 6129488072);

-- 6. Другие аккаунты с тем же номером
SELECT o.telegram_id, o.created_at, o.completed_quests, o.withdraw_budget_units / 100.0 AS limit_rub FROM app_users o
WHERE o.telegram_id <> 6129488072 AND o.phone_number = (SELECT phone_number FROM app_users WHERE telegram_id = 6129488072);
