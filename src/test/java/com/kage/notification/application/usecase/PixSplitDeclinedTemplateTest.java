package com.kage.notification.application.usecase;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

class PixSplitDeclinedTemplateTest {

    @Test
    void comMotivo_eQuantoAindaFalta() {
        NotificationTemplates.Text t = NotificationTemplates.pixSplitDeclined("Caio", "Churrasco", new BigDecimal("30"),
                "Não fui", new BigDecimal("1234.5"));
        assertThat(t.title()).isEqualTo("Caio recusou a parte de \"Churrasco\"");
        assertThat(t.message()).isEqualTo("A parte de R$ 30,00 foi cancelada e não conta mais no que falta. "
                + "Motivo: \"Não fui\". Ainda falta receber R$ 1.234,50 das outras partes.");
    }

    @Test
    void semMotivo_eNadaMaisAReceber() {
        assertThat(NotificationTemplates.pixSplitDeclined("Bia", "Pizza", new BigDecimal("30"), null, BigDecimal.ZERO).message())
                .isEqualTo("A parte de R$ 30,00 foi cancelada e não conta mais no que falta. Não falta mais ninguém pagar.");
    }
}
