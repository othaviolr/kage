-- Teto do total mensal das assinaturas do cartão (opcional): avisa quando uma assinatura nova ou um
-- reajuste faz o total passar dele.
CREATE TABLE card_subscription_caps (
    card_id    UUID           PRIMARY KEY REFERENCES cards (id),
    amount     NUMERIC(19, 2) NOT NULL CHECK (amount > 0),
    updated_at TIMESTAMP(6)   NOT NULL
);
