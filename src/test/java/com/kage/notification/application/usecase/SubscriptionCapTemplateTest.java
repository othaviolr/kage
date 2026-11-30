package com.kage.notification.application.usecase;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

class SubscriptionCapTemplateTest {

    @Test
    void assinaturaNova_passouDoTeto() {
        NotificationTemplates.Text t = NotificationTemplates.subscriptionCapExceeded("Spotify", true,
                new BigDecimal("21.90"), new BigDecimal("111.70"), new BigDecimal("100.00"));
        assertThat(t.title()).isEqualTo("Assinaturas acima do teto");
        assertThat(t.message()).isEqualTo("Com a nova assinatura Spotify (R$ 21,90 por mês), suas assinaturas passaram "
                + "do teto de R$ 100,00: somam R$ 111,70 por mês, R$ 11,70 acima. Veja no app quais dá para pausar ou cancelar.");
    }

    @Test
    void reajuste_jaAcimaDoTeto_continua() {
        NotificationTemplates.Text t = NotificationTemplates.subscriptionCapExceeded("Netflix", false,
                new BigDecimal("5.00"), new BigDecimal("116.70"), new BigDecimal("100"));
        assertThat(t.message()).isEqualTo("Com o reajuste de Netflix (+R$ 5,00 por mês), suas assinaturas continuam "
                + "acima do teto de R$ 100,00: somam R$ 116,70 por mês, R$ 16,70 acima. Veja no app quais dá para pausar "
                + "ou cancelar.");
    }

    @Test
    void totalAntesIgualAoTeto_contaComoPassou() {
        NotificationTemplates.Text t = NotificationTemplates.subscriptionCapExceeded("Netflix", false,
                new BigDecimal("5.00"), new BigDecimal("105.00"), new BigDecimal("100.00"));
        assertThat(t.message()).contains("passaram do teto de R$ 100,00");
    }
}
