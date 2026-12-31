-- Expand only. Existing records keep their data until an explicitly authorized operation.
ALTER TABLE cards.vault_card
    ADD COLUMN erased_at TIMESTAMPTZ,
    ADD COLUMN erasure_policy_id UUID,
    ADD COLUMN erasure_reason VARCHAR(16),
    ALTER COLUMN pan_fingerprint DROP NOT NULL,
    ALTER COLUMN masked_pan DROP NOT NULL,
    ALTER COLUMN expiry_month DROP NOT NULL,
    ALTER COLUMN encryption_key_id DROP NOT NULL,
    ALTER COLUMN encryption_nonce DROP NOT NULL,
    ALTER COLUMN encrypted_card_data DROP NOT NULL,
    ADD CONSTRAINT vault_card_erasure_consistency CHECK (
        (erased_at IS NULL AND erasure_policy_id IS NULL AND erasure_reason IS NULL
            AND pan_fingerprint IS NOT NULL AND masked_pan IS NOT NULL AND expiry_month IS NOT NULL
            AND encryption_key_id IS NOT NULL AND encryption_nonce IS NOT NULL AND encrypted_card_data IS NOT NULL)
        OR
        (erased_at IS NOT NULL AND erasure_policy_id IS NOT NULL AND erasure_reason IS NOT NULL
            AND erasure_reason IN ('REVOKED', 'EXPIRED') AND state = 'REVOKED' AND revoked_at <= erased_at
            AND pan_fingerprint IS NULL AND masked_pan IS NULL AND expiry_month IS NULL
            AND encryption_key_id IS NULL AND encryption_nonce IS NULL AND encrypted_card_data IS NULL)
    );

ALTER TABLE cards.vault_card_audit
    ALTER COLUMN active_key_id DROP NOT NULL,
    DROP CONSTRAINT vault_card_audit_action,
    ADD CONSTRAINT vault_card_audit_action CHECK (
        action IN ('TOKENIZED', 'DUPLICATE_ENROLLMENT', 'CONFIRMED', 'REVOKED', 'RESOLVED', 'ROTATED', 'RENEWED', 'ERASED')
    ),
    ADD CONSTRAINT vault_card_audit_erased_key CHECK (
        (action = 'ERASED' AND active_key_id IS NULL AND previous_key_id IS NOT NULL)
        OR (action <> 'ERASED' AND active_key_id IS NOT NULL)
    );

CREATE INDEX vault_card_retention_review ON cards.vault_card (client_id, token) WHERE erased_at IS NULL;

-- A stale writer must never restore data or rewrite the erasure evidence of an old token.
CREATE FUNCTION cards.protect_erased_vault_card() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'ERASED_VAULT_CARD_READ_ONLY' USING ERRCODE = '23514';
END
$$;
CREATE TRIGGER protect_erased_vault_card BEFORE UPDATE ON cards.vault_card
    FOR EACH ROW WHEN (OLD.erased_at IS NOT NULL) EXECUTE FUNCTION cards.protect_erased_vault_card();
