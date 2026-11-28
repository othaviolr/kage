package com.kage.card.domain.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.Normalizer;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Assinatura = o mesmo estabelecimento cobrando todo mês. Ninguém avisa o banco que a compra é uma
 * assinatura (a bandeira manda uma compra como outra qualquer), então ela é deduzida do histórico:
 *
 * <ul>
 *   <li>só compras à vista (parcela não é assinatura);</li>
 *   <li>mesmo estabelecimento: a descrição normalizada ({@link #merchantKey}) — sem acento, maiúsculas,
 *       sem pontuação nem números soltos ("NETFLIX.COM 0123" = "NETFLIX");</li>
 *   <li>ritmo mensal: a sequência mais recente de cobranças com {@value #MIN_DAYS} a {@value #MAX_DAYS}
 *       dias entre uma e outra (dia 31 → 28 de fevereiro cabe). Uma compra avulsa fora do ritmo encerra
 *       a sequência;</li>
 *   <li>pelo menos duas cobranças seguidas de valor igual, na moeda do estabelecimento — é o que
 *       separa a assinatura do mercado do mês, que nunca dá o mesmo valor. Depois disso o valor pode
 *       mudar (reajuste) que continua sendo a mesma assinatura.</li>
 * </ul>
 *
 * Em moeda estrangeira o valor comparado é o da moeda (USD 10,00 todo mês é o mesmo valor, mesmo com
 * o real variando); o custo em reais é o da última cobrança, com o IOF.
 */
public final class SubscriptionPolicy {

    public static final int MIN_DAYS = 20;
    public static final int MAX_DAYS = 40;
    /** Sem cobrança há mais que isso desde a última: parece cancelada. */
    public static final int INACTIVE_AFTER_DAYS = 40;

    /** Palavras que não identificam o estabelecimento ("NETFLIX.COM" e "NETFLIX" são o mesmo). */
    private static final Set<String> NOISE = Set.of("WWW", "COM", "BR");

    /**
     * Uma compra à vista.
     *
     * @param currency moeda em que o estabelecimento cobra ("BRL" em reais); {@code amount} nela
     * @param cost     o que pesou no cartão, em reais (com o IOF na internacional)
     */
    public record Charge(UUID purchaseId, String description, LocalDateTime chargedAt, String currency,
                         BigDecimal amount, BigDecimal cost) {}

    /**
     * Mudança de valor entre duas cobranças seguidas.
     *
     * @param percent variação sobre o valor antigo, 1 casa (negativo = baixou)
     */
    public record PriceChange(String currency, BigDecimal from, BigDecimal to, BigDecimal percent, LocalDate at) {}

    /** @param charges a sequência mensal, da mais antiga para a mais recente */
    public record Detected(String key, List<Charge> charges) {

        public Charge last() {
            return charges.get(charges.size() - 1);
        }

        /**
         * O nome com que a assinatura apareceu: a descrição da 1ª cobrança da sequência. O descritor muda com o
         * tempo ("Netflix" → "NETFLIX.COM"), o nome não; o cliente ainda pode renomear.
         */
        public String name() {
            return charges.get(0).description().trim();
        }

        /** A mudança entre a penúltima e a última cobrança; vazio se o valor (ou a moeda) não mudou. */
        public Optional<PriceChange> latestChange() {
            return change(charges.get(charges.size() - 2), last());
        }

        /** A mudança da cobrança {@code index} (da sequência) em relação à anterior; vazio na 1ª ou sem mudança. */
        public Optional<PriceChange> changeAt(int index) {
            if (index <= 0 || index >= charges.size()) return Optional.empty();
            return change(charges.get(index - 1), charges.get(index));
        }

        /** A mudança de valor mais recente da sequência. */
        public Optional<PriceChange> lastPriceChange() {
            for (int i = charges.size() - 1; i > 0; i--) {
                Optional<PriceChange> change = change(charges.get(i - 1), charges.get(i));
                if (change.isPresent()) return change;
            }
            return Optional.empty();
        }

        public boolean activeOn(LocalDate today) {
            return !today.isAfter(last().chargedAt().toLocalDate().plusDays(INACTIVE_AFTER_DAYS));
        }

        /** Mesmo dia, no mês seguinte ao da última (dia 31 → último dia do mês curto). */
        public LocalDate nextChargeDate() {
            return last().chargedAt().toLocalDate().plusMonths(1);
        }
    }

    private SubscriptionPolicy() {
    }

    /** "Netflix.com *0123" → "NETFLIX"; nulo se não sobra nada que identifique o estabelecimento. */
    public static String merchantKey(String description) {
        if (description == null) return null;
        String plain = Normalizer.normalize(description, Normalizer.Form.NFD).replaceAll("\\p{M}", "")
                .toUpperCase(Locale.ROOT);
        String key = Arrays.stream(plain.split("[^A-Z0-9]+"))
                .filter(token -> !token.isEmpty() && !token.matches("\\d+") && !NOISE.contains(token))
                .collect(Collectors.joining(" "));
        return key.isEmpty() ? null : key;
    }

    /** As assinaturas entre as compras à vista de um cartão, na ordem em que o estabelecimento apareceu. */
    public static List<Detected> detect(List<Charge> charges) {
        Map<String, List<Charge>> byMerchant = new LinkedHashMap<>();
        charges.stream().sorted(ORDER).forEach(charge -> {
            String key = merchantKey(charge.description());
            if (key != null) byMerchant.computeIfAbsent(key, k -> new ArrayList<>()).add(charge);
        });
        List<Detected> detected = new ArrayList<>();
        byMerchant.forEach((key, list) -> detectOne(key, list).ifPresent(detected::add));
        return detected;
    }

    /** {@code sameMerchant}: as compras de um estabelecimento só, em qualquer ordem. */
    public static Optional<Detected> detectOne(String key, List<Charge> sameMerchant) {
        if (sameMerchant.size() < 2) return Optional.empty();
        List<Charge> sorted = sameMerchant.stream().sorted(ORDER).toList();
        // a sequência mensal que termina na cobrança mais recente
        List<Charge> run = new ArrayList<>();
        run.add(sorted.get(sorted.size() - 1));
        for (int i = sorted.size() - 2; i >= 0; i--) {
            long days = ChronoUnit.DAYS.between(sorted.get(i).chargedAt().toLocalDate(),
                    run.get(run.size() - 1).chargedAt().toLocalDate());
            if (days < MIN_DAYS || days > MAX_DAYS) break;
            run.add(sorted.get(i));
        }
        if (run.size() < 2) return Optional.empty();
        Collections.reverse(run);
        boolean repeated = false;
        for (int i = 1; i < run.size() && !repeated; i++) {
            repeated = sameValue(run.get(i - 1), run.get(i));
        }
        return repeated ? Optional.of(new Detected(key, List.copyOf(run))) : Optional.empty();
    }

    private static boolean sameValue(Charge a, Charge b) {
        return a.currency().equals(b.currency()) && a.amount().compareTo(b.amount()) == 0;
    }

    private static Optional<PriceChange> change(Charge before, Charge after) {
        if (!before.currency().equals(after.currency()) || before.amount().compareTo(after.amount()) == 0) {
            return Optional.empty();
        }
        BigDecimal percent = after.amount().subtract(before.amount()).multiply(BigDecimal.valueOf(100))
                .divide(before.amount(), 1, RoundingMode.HALF_UP);
        return Optional.of(new PriceChange(after.currency(), before.amount(), after.amount(), percent,
                after.chargedAt().toLocalDate()));
    }

    private static final Comparator<Charge> ORDER = Comparator.comparing(Charge::chargedAt)
            .thenComparing(c -> c.purchaseId().toString());
}
