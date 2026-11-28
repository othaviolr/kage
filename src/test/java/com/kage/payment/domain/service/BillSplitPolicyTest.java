package com.kage.payment.domain.service;

import com.kage.shared.domain.exception.ValidationException;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class BillSplitPolicyTest {

    private static BillSplitPolicy.Participant p(String name) {
        return new BillSplitPolicy.Participant(name, null);
    }

    private static BillSplitPolicy.Participant p(String name, String amount) {
        return new BillSplitPolicy.Participant(name, new BigDecimal(amount));
    }

    private static BigDecimal v(String amount) {
        return new BigDecimal(amount);
    }

    @Test
    void centavoQueSobra_vaiParaOsParticipantes_quemOrganizouFicaComAParteIgual() {
        BillSplitPolicy.Split split = BillSplitPolicy.split(v("100.00"), List.of(p("Ana"), p("Bruno")), true);
        assertThat(split.parts()).containsExactly(v("33.34"), v("33.33"));
        assertThat(split.ownerAmount()).isEqualByComparingTo("33.33");

        BillSplitPolicy.Split eleven = BillSplitPolicy.split(v("100.00"), List.of(p("A"), p("B"), p("C"), p("D"), p("E"),
                p("F"), p("G"), p("H"), p("I"), p("J")), true); // 100 / 11 = 9,09 e sobram 1 centavo × 1
        assertThat(eleven.parts().stream().reduce(BigDecimal.ZERO, BigDecimal::add).add(eleven.ownerAmount()))
                .isEqualByComparingTo("100.00");
        assertThat(eleven.ownerAmount()).isEqualByComparingTo("9.09");
    }

    @Test
    void semQuemOrganizou_oTotalEntreOsParticipantes() {
        BillSplitPolicy.Split split = BillSplitPolicy.split(v("100.00"), List.of(p("Ana"), p("Bruno"), p("Caio")), false);
        assertThat(split.parts()).containsExactly(v("33.34"), v("33.33"), v("33.33"));
        assertThat(split.ownerAmount()).isNull();
    }

    @Test
    void valorCombinado_eORestoDivididoIgual() {
        // Ana tomou o vinho: 120; o resto (180) entre Bruno e quem organizou
        BillSplitPolicy.Split split = BillSplitPolicy.split(v("300.00"), List.of(p("Ana", "120"), p("Bruno")), true);
        assertThat(split.parts()).containsExactly(v("120.00"), v("90.00"));
        assertThat(split.ownerAmount()).isEqualByComparingTo("90.00");

        // todos com valor e quem organizou entra: ele fica com o que sobra
        BillSplitPolicy.Split owner = BillSplitPolicy.split(v("300.00"), List.of(p("Ana", "100"), p("Bruno", "100")), true);
        assertThat(owner.ownerAmount()).isEqualByComparingTo("100.00");

        // todos com valor, sem quem organizou: tem de bater com o total
        BillSplitPolicy.Split exact = BillSplitPolicy.split(v("300.00"), List.of(p("Ana", "100"), p("Bruno", "200")), false);
        assertThat(exact.parts()).containsExactly(v("100.00"), v("200.00"));
        assertThatThrownBy(() -> BillSplitPolicy.split(v("300.00"), List.of(p("Ana", "100"), p("Bruno", "150")), false))
                .isInstanceOf(ValidationException.class)
                .hasMessage("As partes somam R$ 250,00, mas o total é R$ 300,00");
    }

    @Test
    void combinadoQueNaoDeixaOQueDividir_recusa() {
        assertThatThrownBy(() -> BillSplitPolicy.split(v("100.00"), List.of(p("Ana", "100"), p("Bruno")), true))
                .isInstanceOf(ValidationException.class)
                .hasMessage("As partes combinadas (R$ 100,00) não deixam o que dividir do total de R$ 100,00");
    }

    @Test
    void validacoes() {
        assertThatThrownBy(() -> BillSplitPolicy.split(v("100"), List.of(), true)).isInstanceOf(ValidationException.class)
                .hasMessage("Informe quem vai dividir a conta");
        assertThatThrownBy(() -> BillSplitPolicy.split(v("100"), List.of(p("Ana"), p(" ana ")), true))
                .isInstanceOf(ValidationException.class).hasMessage("Nome repetido: ana");
        assertThatThrownBy(() -> BillSplitPolicy.split(v("100"), List.of(p(" ")), true))
                .isInstanceOf(ValidationException.class).hasMessage("Informe o nome de cada pessoa");
        assertThatThrownBy(() -> BillSplitPolicy.split(v("100"), List.of(p("A".repeat(41))), true))
                .isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> BillSplitPolicy.split(v("100"), List.of(p("Ana", "10.005")), true))
                .isInstanceOf(ValidationException.class).hasMessage("Parte de Ana com no máximo 2 casas decimais");
        assertThatThrownBy(() -> BillSplitPolicy.split(v("100"), List.of(p("Ana", "0")), true))
                .isInstanceOf(ValidationException.class).hasMessage("Parte de Ana deve ser maior que zero");
        List<BillSplitPolicy.Participant> many = new ArrayList<>();
        for (int i = 0; i < 31; i++) many.add(p("Pessoa " + i));
        assertThatThrownBy(() -> BillSplitPolicy.split(v("1000"), many, true)).isInstanceOf(ValidationException.class)
                .hasMessage("Divida entre até 30 pessoas");
        // nome com espaços a mais: normalizado
        assertThat(BillSplitPolicy.name("  Ana   Clara ")).isEqualTo("Ana Clara");
    }
}
