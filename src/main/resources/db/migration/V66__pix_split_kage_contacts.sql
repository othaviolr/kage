-- Divisão com contatos Kage: a parte de quem foi informado pela chave PIX de um cliente Kage guarda a conta
-- dele, que recebe o pedido no app, vê as partes que deve e paga com um toque (nulo = participante só com nome).
ALTER TABLE pix_split_parts ADD COLUMN debtor_account_id UUID;

CREATE INDEX pix_split_parts_debtor_idx ON pix_split_parts (debtor_account_id) WHERE debtor_account_id IS NOT NULL;
