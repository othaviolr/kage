-- Nome que o cliente deu a uma assinatura (sem linha = a descrição da 1ª cobrança).
CREATE TABLE card_subscription_names (
    card_id      UUID         NOT NULL REFERENCES cards (id),
    merchant_key VARCHAR(255) NOT NULL,
    name         VARCHAR(40)  NOT NULL,
    updated_at   TIMESTAMP(6) NOT NULL,
    PRIMARY KEY (card_id, merchant_key)
);
