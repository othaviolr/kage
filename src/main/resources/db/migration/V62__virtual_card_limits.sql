-- Teto por fatura de um cartão virtual (opcional): a compra que passaria dele é recusada.
CREATE TABLE virtual_card_limits (
    virtual_card_id UUID           PRIMARY KEY REFERENCES virtual_cards (id),
    card_id         UUID           NOT NULL REFERENCES cards (id),
    monthly_limit   NUMERIC(19, 2) NOT NULL CHECK (monthly_limit > 0),
    updated_at      TIMESTAMP(6)   NOT NULL
);
