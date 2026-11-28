-- Lembrete da próxima cobrança de uma assinatura: um por estabelecimento e data esperada da cobrança.
CREATE TABLE card_subscription_reminders (
    card_id      UUID         NOT NULL REFERENCES cards (id),
    merchant_key VARCHAR(255) NOT NULL,
    charge_date  DATE         NOT NULL,
    reminded_at  TIMESTAMP(6) NOT NULL,
    PRIMARY KEY (card_id, merchant_key, charge_date)
);
