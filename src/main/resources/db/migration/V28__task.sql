-- F8 : tâche longue exécutée en arrière-plan pour un utilisateur (« Mes tâches »). Réservée par un worker
-- (FOR UPDATE SKIP LOCKED) sous bail renouvelé ; supprimée avec la conversation à laquelle elle est liée.
CREATE TABLE task (
    id                UUID         PRIMARY KEY,
    user_uuid         VARCHAR(255) NOT NULL,
    conversation_uuid VARCHAR(255),
    type              VARCHAR(64)  NOT NULL,
    title             VARCHAR(255) NOT NULL,
    status            VARCHAR(16)  NOT NULL,
    input             JSONB        NOT NULL,
    result            JSONB,
    error             VARCHAR(1000),
    attempt           INT          NOT NULL DEFAULT 0,
    created_at        TIMESTAMP(6) NOT NULL,
    started_at        TIMESTAMP(6),
    finished_at       TIMESTAMP(6),
    lease_until       TIMESTAMP(6),
    seen_at           TIMESTAMP(6)
);

CREATE INDEX idx_task_user ON task (user_uuid, created_at DESC);
CREATE INDEX idx_task_queued ON task (created_at) WHERE status = 'QUEUED';
CREATE INDEX idx_task_running_lease ON task (lease_until) WHERE status = 'RUNNING';
