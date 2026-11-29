package com.kage.card.domain.service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

/**
 * Quanto o cliente deixou de pagar a uma assinatura por tê-la pausado ou cancelado (apagando o cartão
 * virtual exclusivo dela). O Kage não sabe o que o estabelecimento teria cobrado, então estima: cada mês
 * em que a cobrança era esperada e não veio vale o valor da última cobrança antes da pausa ou do
 * cancelamento (em reais, com o IOF, se for internacional).
 *
 * <ul>
 *   <li>a cobrança esperada é a do mesmo dia, nos meses seguintes ao da última cobrança (como em
 *       {@link SubscriptionPolicy.Detected#nextChargeDate});</li>
 *   <li>só conta se a última cobrança antes do bloqueio foi no virtual exclusivo: se a assinatura ainda
 *       cobrava no cartão físico, pausar ou apagar o virtual não impedia nada;</li>
 *   <li>a contagem para na primeira cobrança de verdade depois do bloqueio (voltou a pagar);</li>
 *   <li>pausa: os meses que caem entre o início e a véspera da volta; os que ainda não chegaram saem como
 *       "vai economizar" ({@link Skipped#upcoming});</li>
 *   <li>cancelamento: os meses já passados desde o dia em que o virtual foi apagado, até um novo virtual
 *       exclusivo do mesmo estabelecimento e no máximo {@value #MAX_CANCELLED_MONTHS} — depois de um ano
 *       a conta deixa de ser uma estimativa honesta;</li>
 *   <li>um mês nunca conta duas vezes (pausa que terminou porque o virtual foi apagado).</li>
 * </ul>
 */
public final class SubscriptionSavingsPolicy {

    /** O cancelamento conta no máximo tantas cobranças. */
    public static final int MAX_CANCELLED_MONTHS = 12;

    public enum Reason { PAUSED, CANCELLED }

    /**
     * Um tempo em que o virtual exclusivo recusava as cobranças.
     *
     * @param start         primeiro dia bloqueado
     * @param end           primeiro dia em que voltou a aceitar (exclusive); nulo = não voltou
     * @param virtualCardId o virtual exclusivo bloqueado
     */
    public record Block(Reason reason, LocalDate start, LocalDate end, UUID virtualCardId) {}

    /**
     * Uma cobrança que não aconteceu.
     *
     * @param amount   o que ela custaria, em reais
     * @param upcoming ainda não chegou o dia (pausa em andamento)
     */
    public record Skipped(LocalDate date, BigDecimal amount, Reason reason, boolean upcoming) {}

    private SubscriptionSavingsPolicy() {
    }

    /**
     * @param charges  as cobranças da assinatura
     * @param blocks   as pausas e os cancelamentos dela
     * @param paidWith o virtual em que cada compra foi feita (purchaseId → virtual); compra no físico fica de fora
     * @return as cobranças puladas, por data
     */
    public static List<Skipped> skipped(List<SubscriptionPolicy.Charge> charges, List<Block> blocks,
                                        Map<UUID, UUID> paidWith, LocalDate today) {
        List<SubscriptionPolicy.Charge> sorted = charges.stream()
                .sorted(Comparator.comparing(SubscriptionPolicy.Charge::chargedAt)).toList();
        TreeMap<LocalDate, Skipped> skipped = new TreeMap<>();
        blocks.stream().sorted(Comparator.comparing(Block::start)).forEach(block -> {
            SubscriptionPolicy.Charge anchor = null;
            SubscriptionPolicy.Charge next = null;
            for (SubscriptionPolicy.Charge c : sorted) {
                if (!c.chargedAt().toLocalDate().isAfter(block.start())) anchor = c;
                else if (next == null) next = c;
            }
            if (anchor == null || !block.virtualCardId().equals(paidWith.get(anchor.purchaseId()))) return;
            LocalDate last = anchor.chargedAt().toLocalDate();
            // já parecia cancelada quando o bloqueio começou (sem contar os dias pausados): não economizou nada
            if (block.start().isAfter(last.plusDays(SubscriptionPolicy.INACTIVE_AFTER_DAYS + pausedDays(blocks, last, block.start())))) {
                return;
            }
            LocalDate resumed = next == null ? null : next.chargedAt().toLocalDate();
            int counted = 0;
            for (int months = 1; months <= 240; months++) {
                LocalDate date = last.plusMonths(months);
                if (block.end() != null && !date.isBefore(block.end())) break;
                if (resumed != null && !date.isBefore(resumed)) break;
                if (block.reason() == Reason.CANCELLED && (date.isAfter(today) || counted >= MAX_CANCELLED_MONTHS)) break;
                if (date.isBefore(block.start())) continue; // devia ter cobrado antes do bloqueio
                counted++;
                skipped.putIfAbsent(date, new Skipped(date, anchor.cost(), block.reason(), date.isAfter(today)));
            }
        });
        return new ArrayList<>(skipped.values());
    }

    private static long pausedDays(List<Block> blocks, LocalDate start, LocalDate end) {
        return blocks.stream().filter(b -> b.reason() == Reason.PAUSED && b.end() != null)
                .mapToLong(b -> new SubscriptionPolicy.Paused(b.start(), b.end()).overlap(start, end)).sum();
    }
}
