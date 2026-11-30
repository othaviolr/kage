package com.kage.notification.application.usecase;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class SubscriptionSavingsTemplateTest {

    @Test
    void umaAssinatura_semOTotalDoAnoQuandoEleEOMesmo() {
        NotificationTemplates.Text t = NotificationTemplates.subscriptionSavings("2035-04", new BigDecimal("21.90"),
                List.of(new NotificationTemplates.Saved("Spotify", true, new BigDecimal("21.90"))), 2035, new BigDecimal("21.90"));
        assertThat(t.title()).isEqualTo("Você economizou R$ 21,90 com assinaturas na fatura de 04/2035");
        assertThat(t.message()).isEqualTo("Não cobrou nesta fatura: Spotify (cancelada, R$ 21,90).");
    }

    @Test
    void varias_comOTotalDoAno() {
        NotificationTemplates.Text t = NotificationTemplates.subscriptionSavings("2035-05", new BigDecimal("71.80"),
                List.of(new NotificationTemplates.Saved("Netflix", false, new BigDecimal("39.90")),
                        new NotificationTemplates.Saved("Spotify", true, new BigDecimal("21.90")),
                        new NotificationTemplates.Saved("Clube do Café", false, new BigDecimal("10"))),
                2035, new BigDecimal("1234.5"));
        assertThat(t.message()).isEqualTo("Não cobraram nesta fatura: Netflix (pausada, R$ 39,90), Spotify (cancelada, "
                + "R$ 21,90) e Clube do Café (pausada, R$ 10,00). Em 2035, você já economizou R$ 1.234,50.");
    }
}
