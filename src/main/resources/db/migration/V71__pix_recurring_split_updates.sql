-- Divisão recorrente editada (valor, pessoas, dia, chave...): vale a partir da próxima divisão gerada.
ALTER TABLE pix_recurring_splits ADD COLUMN updated_at TIMESTAMP(6);
