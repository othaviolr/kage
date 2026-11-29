package com.kage.card.application.usecase;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

class CardSubscriptionsSavingsMessageTest {

    private static String message(String pausing, String cancelling, String upcoming) {
        return CardSubscriptions.savingsMessage(2035, new BigDecimal(pausing), new BigDecimal(cancelling), new BigDecimal(upcoming));
    }

    @Test
    void frase_dizComoEconomizou() {
        assertThat(message("0", "1234.50", "0")).isEqualTo("Você economizou R$ 1.234,50 em 2035 cancelando assinaturas.");
        assertThat(message("10", "0", "0")).isEqualTo("Você economizou R$ 10,00 em 2035 pausando assinaturas.");
        assertThat(message("10", "5", "0")).isEqualTo("Você economizou R$ 15,00 em 2035 pausando e cancelando assinaturas.");
    }

    @Test
    void soComPausaEmAndamento_dizQuantoVaiEconomizar() {
        assertThat(message("0", "0", "39.90")).isEqualTo("Com as pausas em andamento, você vai economizar R$ 39,90 em 2035.");
    }
}
