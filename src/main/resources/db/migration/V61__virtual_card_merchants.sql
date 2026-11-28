-- Cartão virtual exclusivo de um estabelecimento (criado a partir de uma assinatura): só aceita compras
-- dele (mesma chave do SubscriptionPolicy.merchantKey); de outro, a compra é recusada.
CREATE TABLE virtual_card_merchants (
    virtual_card_id UUID         PRIMARY KEY REFERENCES virtual_cards (id),
    card_id         UUID         NOT NULL REFERENCES cards (id),
    merchant_key    VARCHAR(255) NOT NULL,
    merchant_name   VARCHAR(255) NOT NULL,
    created_at      TIMESTAMP(6) NOT NULL
);

CREATE INDEX virtual_card_merchants_card_idx ON virtual_card_merchants (card_id, merchant_key);
