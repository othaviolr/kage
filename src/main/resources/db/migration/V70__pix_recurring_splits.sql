-- Divisão recorrente: a mesma conta dividida todo mês (aluguel, internet da república) com as mesmas
-- pessoas e valores; no dia escolhido, o Kage gera a divisão do mês (pix_splits) com cobranças novas.
CREATE TABLE pix_recurring_splits (
    id             UUID           PRIMARY KEY,
    account_id     UUID           NOT NULL REFERENCES accounts (id),
    pix_key        VARCHAR(100)   NOT NULL,
    description    VARCHAR(32)    NOT NULL,
    total          NUMERIC(19, 2) NOT NULL CHECK (total > 0),
    include_me     BOOLEAN        NOT NULL,
    day_of_month   SMALLINT       NOT NULL CHECK (day_of_month BETWEEN 1 AND 28),
    valid_for_days SMALLINT       NOT NULL CHECK (valid_for_days BETWEEN 1 AND 28),
    -- o dia da próxima divisão; parada = não gera mais
    next_run_on    DATE           NOT NULL,
    created_at     TIMESTAMP(6)   NOT NULL,
    stopped_at     TIMESTAMP(6)
);

CREATE INDEX pix_recurring_splits_account_idx ON pix_recurring_splits (account_id, created_at DESC);
CREATE INDEX pix_recurring_splits_due_idx ON pix_recurring_splits (next_run_on) WHERE stopped_at IS NULL;

-- Quem divide, como foi informado (nome e/ou chave PIX de um cliente Kage; valor nulo = parte igual).
CREATE TABLE pix_recurring_split_participants (
    recurring_id UUID           NOT NULL REFERENCES pix_recurring_splits (id),
    position     SMALLINT       NOT NULL,
    name         VARCHAR(40),
    amount       NUMERIC(19, 2) CHECK (amount > 0),
    pix_key      VARCHAR(100),
    PRIMARY KEY (recurring_id, position)
);

-- Cada mês: a divisão gerada ou, se não deu, o motivo. Um por mês.
CREATE TABLE pix_recurring_split_runs (
    recurring_id UUID         NOT NULL REFERENCES pix_recurring_splits (id),
    period       CHAR(7)      NOT NULL,
    split_id     UUID         UNIQUE REFERENCES pix_splits (id),
    failure      VARCHAR(200),
    created_at   TIMESTAMP(6) NOT NULL,
    PRIMARY KEY (recurring_id, period),
    CHECK ((split_id IS NULL) <> (failure IS NULL))
);
