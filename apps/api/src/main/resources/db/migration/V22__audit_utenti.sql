-- Registro delle operazioni che l'amministratore dell'azienda fa sugli utenti (voce 5.4, ADR 0027).
-- Non contiene mai password. Le operazioni della console di piattaforma stanno in platform_audit.
CREATE TABLE audit_utenti (
    id          UUID PRIMARY KEY,
    tenant_id   UUID        NOT NULL REFERENCES tenants (id) ON DELETE CASCADE,
    actor_id    TEXT        NOT NULL,                       -- claim sub di chi ha operato
    actor_name  TEXT,
    action      TEXT        NOT NULL,                       -- user.invite, user.role, user.enable, user.disable, user.reinvite
    details     JSONB       NOT NULL DEFAULT '{}'::jsonb,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX audit_utenti_tenant_created_idx ON audit_utenti (tenant_id, created_at DESC);
CALL enable_tenant_rls('audit_utenti');
