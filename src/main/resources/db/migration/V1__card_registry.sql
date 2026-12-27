CREATE SCHEMA IF NOT EXISTS cards;
CREATE TABLE cards.card (
    id uuid PRIMARY KEY, client_id uuid NOT NULL, holder_id uuid NOT NULL, account_id uuid NOT NULL,
    provider_code varchar(32) NOT NULL, bank_card_id varchar(128), state varchar(32) NOT NULL,
    pending_command uuid, revision bigint NOT NULL CHECK (revision >= 0), snapshot_json text NOT NULL,
    created_at timestamptz NOT NULL, updated_at timestamptz NOT NULL,
    UNIQUE (provider_code, bank_card_id), UNIQUE (id, client_id),
    CHECK (state IN ('ORDERED','INACTIVE','ACTIVE','SUSPENDED','CLOSED','DECLINED'))
);
CREATE INDEX card_client_page ON cards.card (client_id, id);
CREATE INDEX card_holder_page ON cards.card (client_id, holder_id, id);
CREATE TABLE cards.card_command (
    id uuid PRIMARY KEY, card_id uuid NOT NULL, client_id uuid NOT NULL, actor varchar(256) NOT NULL,
    idempotency_key varchar(128) NOT NULL, fingerprint varchar(64) NOT NULL, action varchar(32) NOT NULL,
    mutation_json text NOT NULL, instruction_json text NOT NULL, status varchar(32) NOT NULL,
    request_id varchar(128), rejection_code varchar(64), attempts integer NOT NULL DEFAULT 0 CHECK (attempts >= 0),
    next_attempt timestamptz NOT NULL, lease_id uuid, lease_until timestamptz,
    receipt_fingerprint varchar(64), created_at timestamptz NOT NULL, updated_at timestamptz NOT NULL,
    FOREIGN KEY (card_id, client_id) REFERENCES cards.card(id, client_id),
    UNIQUE (client_id, actor, idempotency_key),
    CHECK (status IN ('QUEUED','IN_FLIGHT','AWAITING_BANK','RETRY','SUCCEEDED','REJECTED'))
);
CREATE INDEX command_dispatch ON cards.card_command(next_attempt) WHERE status NOT IN ('SUCCEEDED','REJECTED');
ALTER TABLE cards.card ADD CONSTRAINT pending_command_fk FOREIGN KEY (pending_command) REFERENCES cards.card_command(id) DEFERRABLE INITIALLY DEFERRED;
CREATE TABLE cards.card_audit (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    card_id uuid NOT NULL REFERENCES cards.card(id), command_id uuid NOT NULL REFERENCES cards.card_command(id),
    actor varchar(256) NOT NULL, event varchar(32) NOT NULL, occurred_at timestamptz NOT NULL
);
