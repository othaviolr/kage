package com.kage.payment.domain.service;

import com.kage.shared.domain.exception.ValidationException;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Dividir a conta: o total entre as pessoas e, se quem organizou também consumiu, ele mesmo. Quem tem
 * valor combinado paga esse valor; o resto é dividido igualmente entre os demais. Os centavos que não
 * dividem certo vão, um a um, para os primeiros participantes sem valor combinado (no máximo 1 centavo
 * a mais que a parte igual); quem organizou fica com a parte igual, sem centavo extra. A soma das
 * partes (com a de quem organizou) é sempre o total.
 */
public final class BillSplitPolicy {

    public static final int MAX_PARTICIPANTS = 30;
    public static final int MAX_NAME = 40;
    private static final BigDecimal CENT = new BigDecimal("0.01");

    /**
     * @param amount nulo = parte igual do que sobra
     * @param pixKey chave PIX de um cliente Kage (ele recebe o pedido no app); nula = só o nome
     */
    public record Participant(String name, BigDecimal amount, String pixKey) {
        public Participant(String name, BigDecimal amount) {
            this(name, amount, null);
        }
    }

    /** @param ownerAmount a parte de quem organizou; nula se ele não entra na divisão */
    public record Split(BigDecimal ownerAmount, List<BigDecimal> parts) {}

    private BillSplitPolicy() {
    }

    /** @param total já validado (maior que zero, 2 casas) */
    public static Split split(BigDecimal total, List<Participant> participants, boolean includeOwner) {
        if (participants == null || participants.isEmpty()) throw new ValidationException("Informe quem vai dividir a conta");
        if (participants.size() > MAX_PARTICIPANTS) {
            throw new ValidationException("Divida entre até " + MAX_PARTICIPANTS + " pessoas");
        }
        Set<String> names = new HashSet<>();
        BigDecimal fixed = BigDecimal.ZERO;
        int flexible = includeOwner ? 1 : 0;
        for (Participant p : participants) {
            String name = name(p.name());
            if (!names.add(name.toLowerCase(Locale.ROOT))) throw new ValidationException("Nome repetido: " + name);
            if (p.amount() == null) {
                flexible++;
            } else {
                if (p.amount().signum() <= 0) throw new ValidationException("Parte de " + name + " deve ser maior que zero");
                if (p.amount().stripTrailingZeros().scale() > 2) {
                    throw new ValidationException("Parte de " + name + " com no máximo 2 casas decimais");
                }
                fixed = fixed.add(p.amount());
            }
        }
        BigDecimal rest = total.subtract(fixed);
        if (flexible == 0) {
            if (rest.signum() != 0) {
                throw new ValidationException("As partes somam " + money(fixed) + ", mas o total é " + money(total));
            }
        } else if (rest.compareTo(CENT.multiply(BigDecimal.valueOf(flexible))) < 0) {
            throw new ValidationException("As partes combinadas (" + money(fixed) + ") não deixam o que dividir do total de "
                    + money(total));
        }

        BigDecimal each = flexible == 0 ? BigDecimal.ZERO
                : rest.divide(BigDecimal.valueOf(flexible), 2, RoundingMode.DOWN);
        int extraCents = flexible == 0 ? 0
                : rest.subtract(each.multiply(BigDecimal.valueOf(flexible))).movePointRight(2).intValueExact();
        List<BigDecimal> parts = new ArrayList<>();
        for (Participant p : participants) {
            if (p.amount() != null) {
                parts.add(p.amount().setScale(2, RoundingMode.UNNECESSARY));
            } else if (extraCents > 0) {
                parts.add(each.add(CENT));
                extraCents--;
            } else {
                parts.add(each);
            }
        }
        // a sobra é menor que o número de partes iguais, e quem organizou é uma delas: cabe nos participantes
        BigDecimal owner = includeOwner ? each : null;
        return new Split(owner, List.copyOf(parts));
    }

    public static String name(String raw) {
        if (raw == null || raw.isBlank()) throw new ValidationException("Informe o nome de cada pessoa");
        String name = raw.strip().replaceAll("\\s+", " ");
        if (name.length() > MAX_NAME) throw new ValidationException("Nome com até " + MAX_NAME + " caracteres: " + name);
        return name;
    }

    /** "R$ 1.234,56" (espaço comum depois do R$). */
    public static String money(BigDecimal amount) {
        return NumberFormat.getCurrencyInstance(Locale.forLanguageTag("pt-BR")).format(amount).replace(' ', ' ');
    }
}
