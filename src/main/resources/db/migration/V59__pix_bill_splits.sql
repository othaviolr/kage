-- Dividir a conta com PIX: o total entre as pessoas, uma cobrança PIX de uso único para cada parte.
CREATE TABLE pix_splits (
    id           UUID           PRIMARY KEY,
    account_id   UUID           NOT NULL REFERENCES accounts (id),
    pix_key      VARCHAR(100)   NOT NULL,
    description  VARCHAR(72)    NOT NULL,
    total        NUMERIC(19, 2) NOT NULL CHECK (total > 0),
    owner_amount NUMERIC(19, 2) CHECK (owner_amount >= 0),
    created_at   TIMESTAMP(6)   NOT NULL,
    cancelled_at TIMESTAMP(6),
    -- quando o último pagou: o aviso "todos pagaram" sai uma vez só
    completed_at TIMESTAMP(6)
);

CREATE INDEX pix_splits_account_idx ON pix_splits (account_id, created_at DESC);

CREATE TABLE pix_split_parts (
    split_id  UUID           NOT NULL REFERENCES pix_splits (id),
    position  SMALLINT       NOT NULL,
    name      VARCHAR(40)    NOT NULL,
    amount    NUMERIC(19, 2) NOT NULL CHECK (amount > 0),
    charge_id UUID           NOT NULL UNIQUE REFERENCES pix_charges (id),
    PRIMARY KEY (split_id, position)
);
