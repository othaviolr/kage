-- Lembrar quem não pagou a divisão: quando cada parte foi lembrada, a validade das partes (para o aviso
-- de vencimento a quem organizou) e quando esse aviso saiu (uma vez por divisão).
ALTER TABLE pix_splits ADD COLUMN expires_at TIMESTAMP(6);
ALTER TABLE pix_splits ADD COLUMN expiry_reminded_at TIMESTAMP(6);
ALTER TABLE pix_split_parts ADD COLUMN reminded_at TIMESTAMP(6);

CREATE INDEX pix_splits_expiring_idx ON pix_splits (expires_at)
    WHERE cancelled_at IS NULL AND completed_at IS NULL AND expiry_reminded_at IS NULL;
