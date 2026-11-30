package com.kage.notification.application.usecase;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class PixRecurringSplitTemplateTest {

    @Test
    void saiu_comContatosKageEOutros() {
        NotificationTemplates.Text t = NotificationTemplates.pixRecurringSplitCreated("Aluguel 01/2027",
                List.of("Bia", "Caio", "Davi"), new BigDecimal("900"), 1);
        assertThat(t.title()).isEqualTo("Divisão do mês: Aluguel 01/2027");
        assertThat(t.message()).isEqualTo("Saíram as cobranças de Bia, Caio e Davi: R$ 900,00 no total. Quem é cliente "
                + "Kage recebeu o pedido no app; mande o código aos outros pelo app.");
    }

    @Test
    void saiu_todosNoApp_ouNinguem() {
        assertThat(NotificationTemplates.pixRecurringSplitCreated("Internet 02/2027", List.of("Bia", "Caio"),
                new BigDecimal("100.50"), 2).message())
                .isEqualTo("Saíram as cobranças de Bia e Caio: R$ 100,50 no total. Todos receberam o pedido no app.");
        assertThat(NotificationTemplates.pixRecurringSplitCreated("Internet 02/2027", List.of("Davi"),
                new BigDecimal("50"), 0).message())
                .isEqualTo("Saiu a cobrança de Davi: R$ 50,00 no total. Mande o código pelo app.");
        assertThat(NotificationTemplates.pixRecurringSplitCreated("Internet 02/2027", List.of("Bia"),
                new BigDecimal("50"), 1).message())
                .isEqualTo("Saiu a cobrança de Bia: R$ 50,00 no total. O pedido chegou no app.");
    }

    @Test
    void naoSaiu_comOMotivoEAProxima() {
        NotificationTemplates.Text t = NotificationTemplates.pixRecurringSplitFailed("Aluguel", "2027-02",
                "A chave PIX não está ativa", LocalDate.of(2027, 3, 10));
        assertThat(t.title()).isEqualTo("Divisão do mês não saiu: Aluguel");
        assertThat(t.message()).isEqualTo("Não deu para gerar a divisão de 02/2027: a chave PIX não está ativa. Crie a "
                + "deste mês pelo app; a próxima sai em 10/03/2027.");
        // sigla no começo fica como está, e o ponto final não dobra
        assertThat(NotificationTemplates.pixRecurringSplitFailed("Aluguel", "2027-02", "PIX fora do ar.",
                LocalDate.of(2027, 3, 10)).message()).startsWith("Não deu para gerar a divisão de 02/2027: PIX fora do ar. Crie");
    }
}
