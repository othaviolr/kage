package com.kage.payment.application.usecase;

import com.kage.shared.domain.pix.PixBrCode;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class PixSplitsMessageTest {

    @Test
    void cabe_descricaoENome() {
        assertThat(PixSplits.message("+5541999991234", "Pizza de sexta", "Ana")).isEqualTo("Pizza de sexta - Ana");
    }

    @Test
    void naoCabe_cortaADescricao_eONomeFicaInteiro() {
        String key = "a".repeat(28) + "@exemplo.com"; // 40 caracteres: sobram 33 para a mensagem
        assertThat(PixBrCode.maxInfoLength(key)).isEqualTo(33);
        assertThat(PixSplits.message(key, "Churrasco de fim de ano da firma toda", "Ana Clara"))
                .isEqualTo("Churrasco de fim de a - Ana Clara");
    }

    @Test
    void chaveQueQuaseNaoDeixaEspaco_soONome() {
        String key = "a".repeat(58) + "@exemplo.com"; // 70: sobram 3
        assertThat(PixSplits.message(key, "Pizza", "Ana Clara")).isEqualTo("Ana");
    }
}
