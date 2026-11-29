package com.kage.card.domain.service;

import com.kage.card.domain.service.SubscriptionSavingsPolicy.Block;
import com.kage.card.domain.service.SubscriptionSavingsPolicy.Reason;
import com.kage.card.domain.service.SubscriptionSavingsPolicy.Skipped;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class SubscriptionSavingsPolicyTest {

    private static final UUID VIRTUAL = UUID.randomUUID();

    private final Map<UUID, UUID> paidWith = new HashMap<>();

    private static LocalDate d(int month, int day) {
        return LocalDate.of(2035, month, day);
    }

    private SubscriptionPolicy.Charge onVirtual(String amount, LocalDate date) {
        SubscriptionPolicy.Charge c = onPhysical(amount, date);
        paidWith.put(c.purchaseId(), VIRTUAL);
        return c;
    }

    private static SubscriptionPolicy.Charge onPhysical(String amount, LocalDate date) {
        return new SubscriptionPolicy.Charge(UUID.randomUUID(), "Netflix", date.atTime(9, 0), "BRL",
                new BigDecimal(amount), new BigDecimal(amount));
    }

    private static Block paused(LocalDate from, LocalDate until) {
        return new Block(Reason.PAUSED, from, until, VIRTUAL);
    }

    private static Block cancelled(LocalDate on, LocalDate until) {
        return new Block(Reason.CANCELLED, on, until, VIRTUAL);
    }

    private List<Skipped> skipped(List<SubscriptionPolicy.Charge> charges, LocalDate today, Block... blocks) {
        return SubscriptionSavingsPolicy.skipped(charges, List.of(blocks), paidWith, today);
    }

    @Test
    void pausa_contaOsMesesQueCaemNela_ateAVesperaDaVolta() {
        var charges = List.of(onVirtual("39.90", d(1, 15)), onVirtual("44.90", d(2, 15)));
        // pausou em 20/02 até 15/05: março e abril não vêm; 15/05 é o dia da volta (cobra)
        assertThat(skipped(charges, d(6, 1), paused(d(2, 20), d(5, 15))))
                .extracting(Skipped::date, Skipped::amount, Skipped::reason, Skipped::upcoming)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(d(3, 15), new BigDecimal("44.90"), Reason.PAUSED, false),
                        org.assertj.core.groups.Tuple.tuple(d(4, 15), new BigDecimal("44.90"), Reason.PAUSED, false));
    }

    @Test
    void pausaEmAndamento_osMesesQueAindaNaoChegaram_saemComoVaiEconomizar() {
        var charges = List.of(onVirtual("39.90", d(1, 15)), onVirtual("39.90", d(2, 15)));
        assertThat(skipped(charges, d(3, 20), paused(d(2, 20), d(6, 1))))
                .extracting(Skipped::date, Skipped::upcoming)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(d(3, 15), false),
                        org.assertj.core.groups.Tuple.tuple(d(4, 15), true),
                        org.assertj.core.groups.Tuple.tuple(d(5, 15), true));
    }

    @Test
    void cancelamento_contaOsMesesJaPassados_eNoMaximoUmAno() {
        var charges = List.of(onVirtual("39.90", d(1, 15)), onVirtual("39.90", d(2, 15)));
        assertThat(skipped(charges, d(5, 20), cancelled(d(3, 1), null)))
                .extracting(Skipped::date).containsExactly(d(3, 15), d(4, 15), d(5, 15));
        assertThat(skipped(charges, LocalDate.of(2037, 1, 1), cancelled(d(3, 1), null)))
                .hasSize(SubscriptionSavingsPolicy.MAX_CANCELLED_MONTHS)
                .last().satisfies(s -> assertThat(s.date()).isEqualTo(LocalDate.of(2036, 2, 15)));
    }

    @Test
    void cancelamento_paraNoNovoVirtualExclusivo_ouNaCobrancaDeVerdade() {
        var charges = List.of(onVirtual("39.90", d(1, 15)), onVirtual("39.90", d(2, 15)));
        assertThat(skipped(charges, d(12, 1), cancelled(d(3, 1), d(5, 1))))
                .extracting(Skipped::date).containsExactly(d(3, 15), d(4, 15));
        var resubscribed = List.of(charges.get(0), charges.get(1), onPhysical("39.90", d(6, 2)));
        assertThat(skipped(resubscribed, d(12, 1), cancelled(d(3, 1), null)))
                .extracting(Skipped::date).containsExactly(d(3, 15), d(4, 15), d(5, 15));
    }

    @Test
    void assinaturaQueCobravaNoFisico_naoEconomizaNada() {
        var charges = List.of(onPhysical("39.90", d(1, 15)), onPhysical("39.90", d(2, 15)));
        assertThat(skipped(charges, d(6, 1), paused(d(2, 20), d(5, 15)), cancelled(d(3, 1), null))).isEmpty();
    }

    @Test
    void jaPareciaCancelada_quandoApagouOVirtual_naoConta() {
        var charges = List.of(onVirtual("39.90", d(1, 15)), onVirtual("39.90", d(2, 15)));
        // sem cobrança há mais de 40 dias quando apagou
        assertThat(skipped(charges, d(12, 1), cancelled(d(4, 1), null))).isEmpty();
        // mas a pausa antes não conta como sumiço: pausou e depois apagou
        assertThat(skipped(charges, d(7, 1), paused(d(2, 20), d(5, 1)), cancelled(d(5, 1), null)))
                .extracting(Skipped::date, Skipped::reason)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(d(3, 15), Reason.PAUSED),
                        org.assertj.core.groups.Tuple.tuple(d(4, 15), Reason.PAUSED),
                        org.assertj.core.groups.Tuple.tuple(d(5, 15), Reason.CANCELLED),
                        org.assertj.core.groups.Tuple.tuple(d(6, 15), Reason.CANCELLED));
    }

    @Test
    void semCobrancaAntesDoBloqueio_naoHaOQueEconomizar() {
        var charges = List.of(onVirtual("39.90", d(5, 15)), onVirtual("39.90", d(6, 15)));
        assertThat(skipped(charges, d(7, 1), paused(d(2, 1), d(3, 1)))).isEmpty();
    }
}
