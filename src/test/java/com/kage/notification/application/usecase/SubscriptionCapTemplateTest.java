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
    void comSugestao_queDaParaPausarPeloApp() {
        NotificationTemplates.Text t = NotificationTemplates.subscriptionCapExceeded("Spotify", true,
                new BigDecimal("21.90"), new BigDecimal("111.70"), new BigDecimal("100.00"),
                new NotificationTemplates.CapSuggestion("Clube do Café", new BigDecimal("30"), new BigDecimal("81.70"), true, true));
        assertThat(t.message()).endsWith("R$ 11,70 acima. Sem Clube do Café (R$ 30,00 por mês), o total volta para "
                + "R$ 81,70, dentro do teto: dá para pausá-la pelo app.");
    }

    @Test
    void comSugestao_queNaoBastaSozinha_eSemVirtual() {
        NotificationTemplates.Text t = NotificationTemplates.subscriptionCapExceeded("Academia", true,
                new BigDecimal("99.90"), new BigDecimal("201.70"), new BigDecimal("100.00"),
                new NotificationTemplates.CapSuggestion("Academia", new BigDecimal("99.90"), new BigDecimal("101.80"), false, false));
        assertThat(t.message()).endsWith("R$ 101,70 acima. Sem Academia (R$ 99,90 por mês), o total cai para R$ 101,80: "
                + "pause pelo cartão virtual exclusivo dela ou cancele com o estabelecimento.");
    }

    @Test
    void totalAntesIgualAoTeto_contaComoPassou() {
        NotificationTemplates.Text t = NotificationTemplates.subscriptionCapExceeded("Netflix", false,
                new BigDecimal("5.00"), new BigDecimal("105.00"), new BigDecimal("100.00"));
        assertThat(t.message()).contains("passaram do teto de R$ 100,00");
    }
}
