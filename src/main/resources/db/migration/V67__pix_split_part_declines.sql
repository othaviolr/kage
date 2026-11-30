-- Recusar a parte da divisão: o contato Kage diz que a parte não é com ele; a cobrança da parte é cancelada,
-- ela sai do que falta receber e quem organizou é avisado (com o motivo, se houver).
ALTER TABLE pix_split_parts ADD COLUMN declined_at TIMESTAMP(6);
ALTER TABLE pix_split_parts ADD COLUMN decline_reason VARCHAR(100);
