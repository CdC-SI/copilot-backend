-- F25e (nLPD) : le corps des mails n'est plus conservé. Retire l'argument "body" des appels send_email déjà
-- journalisés dans chat_history.tool_calls ; l'envoi reste tracé par mail_log (sans corps).
UPDATE chat_history
SET tool_calls = (SELECT jsonb_agg(CASE
                                       WHEN call ->> 'tool' = 'send_email' THEN jsonb_set(call, '{arguments}', (call -> 'arguments') - 'body')
                                       ELSE call END ORDER BY position)
                  FROM jsonb_array_elements(tool_calls) WITH ORDINALITY AS calls(call, position))
WHERE jsonb_typeof(tool_calls) = 'array'
  AND tool_calls @> '[{"tool": "send_email"}]';
