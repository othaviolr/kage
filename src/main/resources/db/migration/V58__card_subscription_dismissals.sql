-- Assinaturas são deduzidas das compras (mesmo estabelecimento e valor todo mês); aqui ficam os
-- estabelecimentos que o cliente disse que não são assinatura (não aparecem nem avisam mudança de valor).
CREATE TABLE card_subscription_dismissals (
    card_id      UUID         NOT NULL REFERENCES cards (id),
    merchant_key VARCHAR(255) NOT NULL,
    dismissed_at TIMESTAMP(6) NOT NULL,
    PRIMARY KEY (card_id, merchant_key)
);
