CREATE SCHEMA IF NOT EXISTS cards;

CREATE TABLE cards.vault_owner_lock (
    client_id UUID NOT NULL,
    holder_id UUID NOT NULL,
    PRIMARY KEY (client_id, holder_id)
);

CREATE TABLE cards.vault_card (
    token UUID PRIMARY KEY,
    client_id UUID NOT NULL,
    holder_id UUID NOT NULL,
    pan_fingerprint VARCHAR(64) NOT NULL,
    masked_pan VARCHAR(16) NOT NULL,
    expiry_month VARCHAR(7) NOT NULL,
    purpose VARCHAR(16) NOT NULL,
    state VARCHAR(16) NOT NULL,
    encryption_key_id VARCHAR(64) NOT NULL,
    encryption_nonce BYTEA NOT NULL,
    encrypted_card_data BYTEA NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    confirmed_at TIMESTAMP WITH TIME ZONE,
    revoked_at TIMESTAMP WITH TIME ZONE,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL,
    version BIGINT NOT NULL DEFAULT 0,
    CONSTRAINT vault_card_owner FOREIGN KEY (client_id, holder_id)
        REFERENCES cards.vault_owner_lock (client_id, holder_id),
    CONSTRAINT vault_card_fingerprint_format CHECK (pan_fingerprint ~ '^[0-9a-f]{64}$'),
    CONSTRAINT vault_card_mask_format CHECK (masked_pan ~ '^\*{12}[0-9]{4}$'),
    CONSTRAINT vault_card_expiry_format CHECK (expiry_month ~ '^[0-9]{4}-(0[1-9]|1[0-2])$'),
    CONSTRAINT vault_card_purpose CHECK (purpose IN ('DEBIT', 'CREDIT', 'BOTH')),
    CONSTRAINT vault_card_state CHECK (state IN ('REGISTERED', 'CONFIRMED', 'REVOKED')),
    CONSTRAINT vault_card_nonce_length CHECK (octet_length(encryption_nonce) = 12),
    CONSTRAINT vault_card_ciphertext_length CHECK (octet_length(encrypted_card_data) BETWEEN 36 AND 43),
    CONSTRAINT vault_card_revocation_timestamp CHECK ((state = 'REVOKED') = (revoked_at IS NOT NULL)),
    CONSTRAINT vault_card_confirmation_timestamp CHECK (state <> 'CONFIRMED' OR confirmed_at IS NOT NULL)
);

CREATE INDEX vault_card_holder_created
    ON cards.vault_card (client_id, holder_id, created_at DESC, token DESC);

CREATE UNIQUE INDEX vault_card_scope_fingerprint
    ON cards.vault_card (client_id, holder_id, pan_fingerprint) WHERE state <> 'REVOKED';

CREATE TABLE cards.vault_card_audit (
    event_id UUID PRIMARY KEY,
    client_id UUID NOT NULL,
    holder_id UUID NOT NULL,
    token UUID NOT NULL REFERENCES cards.vault_card (token),
    action VARCHAR(32) NOT NULL,
    occurred_at TIMESTAMP WITH TIME ZONE NOT NULL,
    previous_key_id VARCHAR(64),
    active_key_id VARCHAR(64) NOT NULL,
    actor VARCHAR(255) NOT NULL,
    related_token UUID REFERENCES cards.vault_card (token),
    CONSTRAINT vault_card_audit_action CHECK (
        action IN ('TOKENIZED', 'DUPLICATE_ENROLLMENT', 'CONFIRMED', 'REVOKED', 'RESOLVED', 'ROTATED', 'RENEWED')
    )
);

CREATE INDEX vault_card_audit_scope_time
    ON cards.vault_card_audit (client_id, token, occurred_at DESC);
