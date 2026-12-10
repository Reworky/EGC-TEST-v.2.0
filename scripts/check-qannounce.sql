-- Почему не пришла карточка рассылки о новом квесте: есть ли квест «Аризона РП», активен ли и что записано о рассылке.
SELECT id, title, active, created_at FROM quests WHERE external_offer_id = 'arizona';
-- отметки по квестам (proposed - черновик уже предлагали) и черновик, ждущий ответа
SELECT s.setting_key, LEFT(s.setting_value, 120) AS value_ FROM app_settings s
WHERE s.setting_key LIKE 'qannounce.pending.%'
   OR s.setting_key IN (SELECT 'qannounce.q.' || CAST(q.id AS VARCHAR) FROM quests q WHERE q.external_offer_id = 'arizona');
