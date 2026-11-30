package com.kage.payment.application.usecase;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.YearMonth;

import static org.assertj.core.api.Assertions.assertThat;

class PixRecurringSplitsDatesTest {

    @Test
    void primeiroDia_hojeSeForODia_senaoOProximo() {
        assertThat(PixRecurringSplits.onOrAfter(LocalDate.of(2027, 1, 5), 5)).isEqualTo(LocalDate.of(2027, 1, 5));
        assertThat(PixRecurringSplits.onOrAfter(LocalDate.of(2027, 1, 5), 10)).isEqualTo(LocalDate.of(2027, 1, 10));
        assertThat(PixRecurringSplits.onOrAfter(LocalDate.of(2027, 1, 31), 28)).isEqualTo(LocalDate.of(2027, 2, 28));
        assertThat(PixRecurringSplits.onOrAfter(LocalDate.of(2027, 12, 20), 1)).isEqualTo(LocalDate.of(2028, 1, 1));
    }

    @Test
    void proximo_depoisDeHoje() {
        assertThat(PixRecurringSplits.after(LocalDate.of(2027, 1, 5), 5)).isEqualTo(LocalDate.of(2027, 2, 5));
        // rodada atrasada (dia 7, com o dia 5): a próxima é a do mês seguinte
        assertThat(PixRecurringSplits.after(LocalDate.of(2027, 3, 7), 5)).isEqualTo(LocalDate.of(2027, 4, 5));
        assertThat(PixRecurringSplits.after(LocalDate.of(2027, 1, 28), 28)).isEqualTo(LocalDate.of(2027, 2, 28));
    }

    @Test
    void descricaoDoMes() {
        assertThat(PixRecurringSplits.monthly("Aluguel", YearMonth.of(2027, 1))).isEqualTo("Aluguel 01/2027");
    }
}
