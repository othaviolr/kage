-- A parte recusada tem destino: quem organizou repassa para outra pessoa (nova parte, nova cobrança) ou
-- fica com ela (soma na parte de quem organizou). Uma vez só por parte recusada.
ALTER TABLE pix_split_parts ADD COLUMN resolution VARCHAR(20) CHECK (resolution IN ('REASSIGNED', 'ABSORBED'));
-- a parte nova, quando foi repassada
ALTER TABLE pix_split_parts ADD COLUMN reassigned_to SMALLINT;
ALTER TABLE pix_split_parts ADD COLUMN resolved_at TIMESTAMP(6);
