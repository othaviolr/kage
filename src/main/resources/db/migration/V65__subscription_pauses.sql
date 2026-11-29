-- Assinatura pausada: o cartão virtual exclusivo fica bloqueado de paused_on até resumes_on (exclusive),
-- quando o job diário o desbloqueia. ended_on: quando a pausa acabou de fato (no dia, ou antes, se o cliente
-- desistiu); nulo = pausa em andamento. O histórico fica: a detecção de assinatura desconta os dias pausados,
-- para pular um mês não quebrar a sequência mensal.
CREATE TABLE card_subscription_pauses (
    id              UUID         PRIMARY KEY,
    card_id         UUID         NOT NULL REFERENCES cards (id),
    merchant_key    VARCHAR(255) NOT NULL,
    virtual_card_id UUID         NOT NULL REFERENCES virtual_cards (id),
    paused_on       DATE         NOT NULL,
    resumes_on      DATE         NOT NULL,
    ended_on        DATE,
    created_at      TIMESTAMP(6) NOT NULL
);

CREATE INDEX card_subscription_pauses_card_idx ON card_subscription_pauses (card_id, merchant_key);
-- uma pausa em andamento por virtual
CREATE UNIQUE INDEX card_subscription_pauses_open_idx ON card_subscription_pauses (virtual_card_id) WHERE ended_on IS NULL;
CREATE INDEX card_subscription_pauses_due_idx ON card_subscription_pauses (resumes_on) WHERE ended_on IS NULL;
