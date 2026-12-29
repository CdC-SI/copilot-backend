-- Traductions zia-translation (tool translate_text) du tour, sur le message assistant :
--   [{"sourceText": "...", "translatedText": "...",
--     "metadata": {"model": "...", "promptName": "...", "promptVersion": "...",
--                  "sourceLanguage": "...", "targetLanguage": "..."}}, ...]
-- Lue par les feedbacks de traduction (chat_feedback.feedback_type = 'TRANSLATION'). NULL : aucune traduction.
ALTER TABLE chat_history ADD COLUMN IF NOT EXISTS translation_meta JSONB;
