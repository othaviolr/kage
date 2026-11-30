package com.kage.notification.application.usecase;

import java.math.BigDecimal;
import java.text.NumberFormat;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/** Textos dos avisos, num lugar só (o tom do app mora aqui). Valores e datas no formato brasileiro. */
public final class NotificationTemplates {

    private static final Locale PT_BR = Locale.forLanguageTag("pt-BR"); // Locale.of é Java 19+; o projeto é 17
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd/MM");
    private static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("MM/yyyy");

    private NotificationTemplates() {
    }

    public record Text(String title, String message) {}

    public static Text depositReceived(BigDecimal amount) {
        return new Text("Depósito recebido", "Entraram " + money(amount) + " na sua conta.");
    }

    public static Text withdrawalMade(BigDecimal amount) {
        return new Text("Saque realizado", "Você sacou " + money(amount) + ".");
    }

    public static Text pixSent(BigDecimal amount) {
        return new Text("PIX enviado", "Seu PIX de " + money(amount) + " foi concluído.");
    }

    public static Text pixReceived(BigDecimal amount) {
        return new Text("Você recebeu um PIX", "Caíram " + money(amount) + " na sua conta.");
    }

    public static Text pixFailed(BigDecimal amount, String reason) {
        return new Text("PIX não concluído", "Seu PIX de " + money(amount) + " não foi concluído: " + reason
                + ". Nenhum valor saiu da sua conta.");
    }

    /** @param message a mensagem da cobrança; nula = cobrança sem mensagem */
    public static Text pixChargePaid(String payerName, BigDecimal amount, String message) {
        String who = payerName == null || payerName.isBlank() ? "Alguém" : payerName;
        String what = message == null || message.isBlank() ? "sua cobrança PIX" : "sua cobrança \"" + message + "\"";
        return new Text("Cobrança paga", who + " pagou " + money(amount) + " de " + what + ".");
    }

    /** A última parte da conta dividida foi paga. */
    public static Text pixSplitCompleted(String description, BigDecimal received, int participantCount) {
        String who = participantCount == 1 ? "A pessoa pagou sua parte" : "As " + participantCount + " pessoas pagaram suas partes";
        return new Text("Conta dividida: todos pagaram", who + " de \"" + description + "\": " + money(received)
                + " recebidos.");
    }

    /** A divisão vence hoje ou amanhã: quem ainda não pagou e quanto falta, para quem organizou cobrar a tempo. */
    public static Text pixSplitExpiring(String description, int daysLeft, java.util.List<String> missing, BigDecimal pending) {
        String when = daysLeft <= 0 ? "hoje" : "amanhã";
        String who = missing.size() == 1 ? missing.get(0)
                : String.join(", ", missing.subList(0, missing.size() - 1)) + " e " + missing.get(missing.size() - 1);
        return new Text("Divisão vence " + when + ": " + description, "Ainda " + (missing.size() == 1 ? "falta " : "faltam ")
                + who + " (" + money(pending) + "). Mande o lembrete pelo app antes que os códigos vençam.");
    }

    /**
     * A divisão do mês de uma recorrente saiu: de quem são as cobranças e o total. Quem é cliente Kage já
     * recebeu o pedido no app; para os outros, quem organizou manda o código.
     */
    public static Text pixRecurringSplitCreated(String description, java.util.List<String> names, BigDecimal pending,
                                                int kageContacts) {
        String who = names.size() == 1 ? names.get(0)
                : String.join(", ", names.subList(0, names.size() - 1)) + " e " + names.get(names.size() - 1);
        String next = kageContacts >= names.size()
                ? (names.size() == 1 ? " O pedido chegou no app." : " Todos receberam o pedido no app.")
                : kageContacts > 0 ? " Quem é cliente Kage recebeu o pedido no app; mande o código aos outros pelo app."
                : names.size() == 1 ? " Mande o código pelo app." : " Mande o código de cada um pelo app.";
        return new Text("Divisão do mês: " + description, (names.size() == 1 ? "Saiu a cobrança de " : "Saíram as cobranças de ")
                + who + ": " + money(pending) + " no total." + next);
    }

    /** A divisão do mês de uma recorrente não saiu: o motivo e quando é a próxima tentativa. */
    public static Text pixRecurringSplitFailed(String description, String period, String reason, LocalDate nextRunOn) {
        String why = reason == null ? "" : reason.endsWith(".") ? reason.substring(0, reason.length() - 1) : reason;
        // "A chave PIX não está ativa" vira "a chave..." depois dos dois pontos (sigla no começo fica como está)
        if (why.length() > 1 && Character.isUpperCase(why.charAt(0)) && !Character.isUpperCase(why.charAt(1))) {
            why = Character.toLowerCase(why.charAt(0)) + why.substring(1);
        }
        return new Text("Divisão do mês não saiu: " + description, "Não deu para gerar a divisão de " + month(period) + ": "
                + why + ". Crie a deste mês pelo app; a próxima sai em "
                + nextRunOn.format(DateTimeFormatter.ofPattern("dd/MM/yyyy")) + ".");
    }

    /** Um cliente Kage dividiu uma conta com quem recebe: a parte dele, para pagar pelo app. */
    public static Text pixSplitRequested(String organizer, String description, BigDecimal amount, java.time.LocalDateTime expiresAt) {
        return new Text(organizer + " dividiu \"" + description + "\" com você", "Sua parte é " + money(amount)
                + splitUntil(expiresAt) + ". Pague pelo app, em Divisões.");
    }

    /** Quem organizou lembrou da parte que falta. */
    public static Text pixSplitReminder(String organizer, String description, BigDecimal amount, java.time.LocalDateTime expiresAt) {
        return new Text("Lembrete de " + organizer + ": \"" + description + "\"", "Falta a sua parte, de " + money(amount)
                + splitUntil(expiresAt) + ". Pague pelo app, em Divisões.");
    }

    /** Quem devia a parte recusou: a cobrança dela foi cancelada; quanto ainda falta receber das outras. */
    public static Text pixSplitDeclined(String name, String description, BigDecimal amount, String reason, BigDecimal pending) {
        String why = reason == null || reason.isBlank() ? "" : " Motivo: \"" + reason + "\".";
        String rest = pending == null || pending.signum() == 0 ? " Não falta mais ninguém pagar."
                : " Ainda falta receber " + money(pending) + " das outras partes.";
        return new Text(name + " recusou a parte de \"" + description + "\"", "A parte de " + money(amount)
                + " foi cancelada e não conta mais no que falta." + why + rest);
    }

    private static String splitUntil(java.time.LocalDateTime expiresAt) {
        return expiresAt == null ? "" : " (vale até " + expiresAt.format(java.time.format.DateTimeFormatter.ofPattern("dd/MM")) + ")";
    }

    public static Text scheduledPixFailed(BigDecimal amount, LocalDate scheduledDate, String reason) {
        return new Text("Seu PIX agendado não foi realizado", "O PIX de " + money(amount) + " agendado para "
                + scheduledDate.format(DATE) + " não foi realizado: " + reason + ". Nenhum valor saiu da sua conta.");
    }

    public static Text pixAutomaticRequested(String receiverName, String description, String frequency,
                                             BigDecimal fixedAmount, LocalDate startDate) {
        String value = fixedAmount != null ? "de " + money(fixedAmount) : "de valor variável";
        return new Text("Pedido de PIX Automático", receiverName + " pediu autorização para cobrar " + description
                + " " + frequencyLabel(frequency) + ", " + value + ", a partir de " + startDate.format(DATE)
                + ". Autorize ou recuse no app; sem resposta até lá, o pedido expira.");
    }

    public static Text pixAutomaticChargeScheduled(String receiverName, String description, BigDecimal amount,
                                                   LocalDate dueDate, int attempt) {
        if (attempt > 1) {
            return new Text("Nova tentativa do PIX Automático", "A cobrança de " + money(amount) + " de " + receiverName
                    + " (" + description + ") não foi paga por falta de saldo ou de limite. Ela será tentada de novo em "
                    + dueDate.format(DATE) + " (tentativa " + attempt + "). Se quiser, cancele até a véspera.");
        }
        return new Text("PIX Automático agendado", receiverName + " vai cobrar " + money(amount) + " em "
                + dueDate.format(DATE) + " (" + description + "). Se quiser, cancele esta cobrança até a véspera.");
    }

    private static String frequencyLabel(String frequency) {
        return switch (frequency) {
            case "WEEKLY" -> "toda semana";
            case "MONTHLY" -> "todo mês";
            case "QUARTERLY" -> "a cada 3 meses";
            case "SEMIANNUAL" -> "a cada 6 meses";
            case "ANNUAL" -> "todo ano";
            default -> frequency;
        };
    }

    public static Text refundSent(BigDecimal amount) {
        return new Text("Estorno de PIX", "Um PIX que você recebeu foi estornado: " + money(amount) + " foram devolvidos.");
    }

    public static Text refundReceived(BigDecimal amount) {
        return new Text("Estorno recebido", "Seu estorno de " + money(amount) + " foi concluído e o valor voltou para a sua conta.");
    }

    public static Text refundFailed(BigDecimal amount, String reason) {
        return new Text("Estorno não concluído", "O estorno de " + money(amount) + " não pôde ser concluído: " + reason + ".");
    }

    public static Text invoiceClosed(String referenceMonth, BigDecimal total, LocalDate dueDate) {
        return new Text("Sua fatura fechou", "A fatura de " + month(referenceMonth) + " fechou em " + money(total)
                + " e vence em " + dueDate.format(DATE) + ".");
    }

    public static Text invoicePaid(String referenceMonth, BigDecimal amount) {
        return new Text("Fatura paga", "Recebemos o pagamento de " + money(amount) + " da fatura de " + month(referenceMonth)
                + ". Seu limite foi liberado.");
    }

    public static Text invoicePartiallyPaid(String referenceMonth, BigDecimal amountPaid, BigDecimal remaining,
                                            BigDecimal minimumPayment, BigDecimal totalPaid) {
        String warning = totalPaid.compareTo(minimumPayment) < 0
                ? " Atenção: você ainda não chegou ao pagamento mínimo de " + money(minimumPayment)
                  + " — abaixo dele há multa e juros de mora."
                : " O que não for pago até o próximo fechamento entra no rotativo, com juros.";
        return new Text("Pagamento recebido", "Recebemos " + money(amountPaid) + " da fatura de " + month(referenceMonth)
                + ". Faltam " + money(remaining) + "." + warning);
    }

    public static Text invoiceRolledOver(String fromMonth, String toMonth, BigDecimal carried, BigDecimal charges, boolean late) {
        return new Text("Saldo da fatura foi para o rotativo", "O saldo de " + money(carried) + " da fatura de "
                + month(fromMonth) + " foi para a fatura de " + month(toMonth) + " com " + money(charges)
                + (late ? " de juros, multa e mora por atraso." : " de juros do rotativo.")
                + " Pagar o total evita novos juros.");
    }

    public static Text disputeOpened(String description, BigDecimal amount, BigDecimal creditedAmount,
                                     String creditMonth, boolean cardBlocked, boolean virtualCardDeleted) {
        StringBuilder body = new StringBuilder("Recebemos sua contestação de \"").append(description).append("\" (")
                .append(money(amount)).append("). Enquanto analisamos, essa compra não é cobrada");
        if (creditedAmount.signum() > 0 && creditMonth != null) {
            body.append(": o que já tinha sido cobrado (").append(money(creditedAmount))
                    .append(") volta como crédito na fatura de ").append(month(creditMonth));
        }
        body.append('.');
        if (cardBlocked) body.append(" Por segurança, bloqueamos seu cartão.");
        if (virtualCardDeleted) {
            body.append(" Por segurança, apagamos o cartão virtual usado nessa compra; seu cartão físico continua funcionando.");
        }
        return new Text("Contestação aberta", body.toString());
    }

    public static Text purchaseApproved(String description, BigDecimal amount, int installments,
                                        BigDecimal installmentAmount, BigDecimal availableLimit, String virtualCardNickname) {
        StringBuilder body = new StringBuilder(money(amount)).append(" em ").append(description);
        if (installments > 1) body.append(", em ").append(installments).append("x de ").append(money(installmentAmount));
        if (virtualCardNickname != null) body.append(", no cartão virtual \"").append(virtualCardNickname).append('"');
        body.append(". Limite disponível: ").append(money(availableLimit))
                .append(". Não reconhece? Bloqueie o cartão pelo app.");
        return new Text("Compra aprovada", body.toString());
    }

    public static Text purchaseDeclined(String description, BigDecimal amount, String reason, String virtualCardNickname) {
        return purchaseDeclined(description, amount, reason, virtualCardNickname, null);
    }

    /** @param currency compra internacional: a moeda do {@code amount}; nula ou BRL = reais */
    public static Text purchaseDeclined(String description, BigDecimal amount, String reason, String virtualCardNickname,
                                        String currency) {
        String where = virtualCardNickname == null ? "" : " no cartão virtual \"" + virtualCardNickname + "\"";
        String value = currency == null || "BRL".equalsIgnoreCase(currency)
                ? money(amount)
                : money(amount).replace("R$", currency.toUpperCase(Locale.ROOT)); // "USD 100,00"
        return new Text("Compra recusada", "A compra de " + value + " em " + description + where
                + " foi recusada: " + reason + ".");
    }

    public static Text loanContracted(BigDecimal released, int installments, BigDecimal installmentAmount,
                                      LocalDate firstDueDate) {
        return new Text("Empréstimo na sua conta", money(released) + " já estão na sua conta. São " + installments
                + " parcelas de " + money(installmentAmount) + ", a primeira em " + firstDueDate.format(DATE)
                + ", debitadas da conta. Mudou de ideia? Dá para desistir em até 7 dias, sem juros nem IOF.");
    }

    public static Text loanInstallmentPaid(int number, int installments, BigDecimal paid, BigDecimal lateCharges,
                                           BigDecimal discount, int remaining) {
        StringBuilder body = new StringBuilder("Parcela ").append(number).append('/').append(installments)
                .append(" do empréstimo paga: ").append(money(paid));
        if (discount != null && discount.signum() > 0) body.append(", com ").append(money(discount)).append(" de desconto por antecipar");
        if (lateCharges != null && lateCharges.signum() > 0) body.append(", com ").append(money(lateCharges)).append(" de multa e juros de atraso");
        body.append(". ").append(remaining == 0 ? "Era a última: seu empréstimo está quitado."
                : "Falta" + (remaining == 1 ? " 1 parcela." : "m " + remaining + " parcelas."));
        return new Text(remaining == 0 ? "Empréstimo quitado" : "Parcela do empréstimo paga", body.toString());
    }

    public static Text loanInstallmentFailed(int number, int installments, BigDecimal due, String reason) {
        return new Text("Parcela do empréstimo não foi paga", "Não conseguimos debitar a parcela " + number + "/" + installments
                + " (" + money(due) + "): " + reason + ". Deixe o saldo na conta: tentamos de novo todo dia. "
                + "Em atraso, a parcela tem multa de 2% e juros de 1% ao mês.");
    }

    public static Text loanPaidOff(BigDecimal paid, BigDecimal discount) {
        String saving = discount != null && discount.signum() > 0 ? ", com " + money(discount) + " de desconto nos juros" : "";
        return new Text("Empréstimo quitado", "Você quitou o empréstimo: " + money(paid) + saving
                + ". A carta de quitação já está disponível no app.");
    }

    public static Text loanRenegotiated(BigDecimal debt, BigDecimal downPayment, int installments,
                                        BigDecimal installmentAmount, java.time.LocalDate firstDueDate) {
        String entry = downPayment != null && downPayment.signum() > 0 ? "entrada de " + money(downPayment) + " e " : "";
        return new Text("Acordo fechado", "Sua dívida de " + money(debt) + " foi renegociada: " + entry + installments
                + " parcelas de " + money(installmentAmount) + ", a 1ª em "
                + firstDueDate.format(java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy"))
                + ". As parcelas atrasadas do contrato anterior foram encerradas.");
    }

    public static Text loanWithdrawn(BigDecimal returned) {
        return new Text("Desistência confirmada", "Cancelamos o empréstimo: " + money(returned)
                + " voltaram para o Kage, sem juros nem IOF.");
    }

    public static Text loanInstallmentDueSoon(int number, int installments, BigDecimal amount, LocalDate dueDate) {
        return new Text("Parcela do empréstimo vence logo", "A parcela " + number + "/" + installments + " ("
                + money(amount) + ") vence em " + dueDate.format(DATE) + " e é debitada da sua conta. "
                + "Deixe o saldo disponível.");
    }

    public static Text cashbackEarned(String referenceMonth, BigDecimal amount, boolean toAccount) {
        return new Text("Você ganhou cashback", "A fatura de " + month(referenceMonth) + " foi paga em dia: "
                + money(amount) + " de cashback (1% das compras) "
                + (toAccount ? "já caíram na sua conta." : "já estão abatendo a próxima fatura."));
    }

    /**
     * 80%: o limite está acabando. 100%: novas compras vão ser recusadas. Se o limite em uso está
     * abaixo do aprovado, o cliente pode subir sozinho pelo app — vale lembrar.
     */
    public static Text limitUsageAlert(int threshold, int usagePercent, BigDecimal creditLimit, BigDecimal approvedLimit,
                                       BigDecimal availableLimit) {
        String raise = approvedLimit != null && approvedLimit.compareTo(creditLimit) > 0
                ? " Se precisar, dá para subir o limite até " + money(approvedLimit) + " pelo app."
                : "";
        if (threshold >= 100) {
            return new Text("Seu limite acabou", "Todo o limite de " + money(creditLimit) + " do seu cartão está em uso: "
                    + "novas compras vão ser recusadas até você pagar a fatura ou antecipar parcelas." + raise);
        }
        return new Text("Você já usou " + usagePercent + "% do limite", "Restam " + money(availableLimit) + " de "
                + money(creditLimit) + " no seu cartão." + raise);
    }

    /**
     * 80%: o orçamento da categoria está acabando. 100%: chegou (ou passou) — quanto passou, se passou.
     * O orçamento é do cliente, não do banco: nada é recusado, é só o aviso.
     */
    public static Text categoryBudgetAlert(String categoryLabel, String referenceMonth, int threshold, int usagePercent,
                                           BigDecimal budget, BigDecimal spent) {
        String spentText = money(spent) + " de " + money(budget) + " em " + categoryLabel + " na fatura de "
                + month(referenceMonth) + ".";
        if (threshold >= 100) {
            BigDecimal over = spent.subtract(budget);
            if (over.signum() > 0) {
                return new Text("Orçamento de " + categoryLabel + " estourado", money(spent) + " em " + categoryLabel
                        + " na fatura de " + month(referenceMonth) + ": " + money(over) + " acima do orçamento de "
                        + money(budget) + ".");
            }
            return new Text("Orçamento de " + categoryLabel + " atingido", spentText);
        }
        return new Text("Você já usou " + usagePercent + "% do orçamento de " + categoryLabel, spentText + " Restam "
                + money(budget.subtract(spent)) + ".");
    }

    /**
     * Assinatura cobrada com valor diferente do mês anterior: de quanto para quanto (na moeda do
     * estabelecimento) e o que dá no ano em reais. Aumento que o cliente não esperava pode ser contestado.
     */
    public static Text subscriptionPriceChanged(String name, String currency, BigDecimal from, BigDecimal to,
                                                BigDecimal percent, BigDecimal annualCost) {
        boolean up = to.compareTo(from) > 0;
        String pct = (up ? "+" : "") + percent.stripTrailingZeros().toPlainString().replace('.', ',') + "%";
        String message = "A cobrança de " + name + " " + (up ? "subiu" : "baixou") + " de " + inCurrency(from, currency)
                + " para " + inCurrency(to, currency) + " (" + pct + "). No ano, são " + money(annualCost) + ".";
        if (up) message += " Se você não esperava o reajuste, confira com o estabelecimento ou conteste a compra.";
        return new Text("Assinatura mais " + (up ? "cara" : "barata") + ": " + name, message);
    }

    /** A 2ª cobrança igual, um mês depois: parece assinatura. Se não for, o cliente tira da lista. */
    public static Text subscriptionDetected(String name, String currency, BigDecimal amount, BigDecimal annualCost,
                                            LocalDate nextChargeDate) {
        return new Text("Nova assinatura: " + name, name + " cobrou " + inCurrency(amount, currency)
                + " de novo, um mês depois: parece uma assinatura. São " + money(annualCost)
                + " por ano, e a próxima cobrança deve vir em " + nextChargeDate.format(DATE)
                + ". Se não for assinatura, tire da lista no app.");
    }

    /**
     * A próxima cobrança vem aí: dá tempo de cancelar com o estabelecimento. Em moeda estrangeira, o
     * valor em reais é o da última cobrança (com IOF) — o câmbio do dia pode mudar.
     */
    public static Text subscriptionUpcoming(String name, String currency, BigDecimal amount, BigDecimal cost,
                                            LocalDate chargeDate, int daysLeft) {
        String when = daysLeft <= 0 ? "hoje" : daysLeft == 1 ? "amanhã" : "em " + daysLeft + " dias";
        String value = currency == null || "BRL".equalsIgnoreCase(currency) ? money(amount)
                : inCurrency(amount, currency) + " (cerca de " + money(cost) + " com IOF)";
        return new Text(name + " cobra " + when, "A próxima cobrança de " + name + ", de " + value
                + ", deve vir em " + chargeDate.format(DATE) + " no seu cartão. Se não usa mais, cancele com o "
                + "estabelecimento antes.");
    }

    /**
     * Uma assinatura nova ou um reajuste fez o total mensal passar do teto (ou subir, já acima dele): o
     * quanto subiu, o total e quanto passou.
     */
    public static Text subscriptionCapExceeded(String name, boolean newSubscription, BigDecimal increase,
                                               BigDecimal monthlyTotal, BigDecimal cap) {
        return subscriptionCapExceeded(name, newSubscription, increase, monthlyTotal, cap, null);
    }

    /**
     * Qual assinatura deixar de lado para voltar ao teto.
     *
     * @param totalAfter o total sem ela; {@code canPause} = tem o virtual exclusivo ativo
     */
    public record CapSuggestion(String name, BigDecimal monthlyCost, BigDecimal totalAfter, boolean withinCap,
                                boolean canPause) {}

    /** Com a sugestão (nula = o texto genérico): qual pausar ou cancelar e como fica o total sem ela. */
    public static Text subscriptionCapExceeded(String name, boolean newSubscription, BigDecimal increase,
                                               BigDecimal monthlyTotal, BigDecimal cap, CapSuggestion suggestion) {
        Text text = capExceededText(name, newSubscription, increase, monthlyTotal, cap);
        if (suggestion == null) return new Text(text.title(), text.message() + " Veja no app quais dá para pausar ou cancelar.");
        String without = "Sem " + suggestion.name() + " (" + money(suggestion.monthlyCost()) + " por mês), o total "
                + (suggestion.withinCap() ? "volta para " + money(suggestion.totalAfter()) + ", dentro do teto"
                : "cai para " + money(suggestion.totalAfter()))
                + (suggestion.canPause() ? ": dá para pausá-la pelo app."
                : ": pause pelo cartão virtual exclusivo dela ou cancele com o estabelecimento.");
        return new Text(text.title(), text.message() + " " + without);
    }

    private static Text capExceededText(String name, boolean newSubscription, BigDecimal increase,
                                        BigDecimal monthlyTotal, BigDecimal cap) {
        String cause = newSubscription ? "a nova assinatura " + name + " (" + money(increase) + " por mês)"
                : "o reajuste de " + name + " (+" + money(increase) + " por mês)";
        BigDecimal over = monthlyTotal.subtract(cap);
        boolean crossed = monthlyTotal.subtract(increase).compareTo(cap) <= 0;
        String total = crossed
                ? "suas assinaturas passaram do teto de " + money(cap) + ": somam " + money(monthlyTotal) + " por mês, "
                        + money(over) + " acima."
                : "suas assinaturas continuam acima do teto de " + money(cap) + ": somam " + money(monthlyTotal)
                        + " por mês, " + money(over) + " acima.";
        return new Text("Assinaturas acima do teto", "Com " + cause + ", " + total);
    }

    /** A pausa da assinatura acabou: o virtual exclusivo voltou a aceitar as cobranças. */
    public static Text subscriptionResumed(String name) {
        return new Text("Assinatura retomada: " + name, "A pausa acabou e o cartão virtual voltou a aceitar as cobranças de "
                + name + ". Se ainda não quer, pause de novo pelo app.");
    }

    /** Assinatura que mudou de valor na fatura (percentual sobre o valor anterior, na moeda dela). */
    public record PriceChange(String name, BigDecimal percent) {}

    /** Uma assinatura que não cobrou na fatura: {@code cancelled} = virtual apagado; senão, pausada. */
    public record Saved(String name, boolean cancelled, BigDecimal amount) {}

    /** O que deixou de pagar na fatura que fechou, pausando e cancelando assinaturas, e quanto já vai no ano. */
    public static Text subscriptionSavings(String referenceMonth, BigDecimal saved, java.util.List<Saved> subscriptions,
                                           int year, BigDecimal savedInYear) {
        java.util.List<String> parts = subscriptions.stream()
                .map(s -> s.name() + " (" + (s.cancelled() ? "cancelada" : "pausada") + ", " + money(s.amount()) + ")").toList();
        String who = parts.size() == 1 ? parts.get(0)
                : String.join(", ", parts.subList(0, parts.size() - 1)) + " e " + parts.get(parts.size() - 1);
        String text = (parts.size() == 1 ? "Não cobrou nesta fatura: " : "Não cobraram nesta fatura: ") + who + ".";
        if (savedInYear != null && savedInYear.compareTo(saved) > 0) {
            text += " Em " + year + ", você já economizou " + money(savedInYear) + ".";
        }
        return new Text("Você economizou " + money(saved) + " com assinaturas na fatura de " + month(referenceMonth), text);
    }

    /**
     * Resumo das assinaturas da fatura que fechou: quantas e quanto (com o custo anual), as que mudaram de
     * valor e as que cobraram na anterior e não nesta.
     */
    public static Text subscriptionSummary(String referenceMonth, int count, BigDecimal total, BigDecimal annualCost,
                                           java.util.List<PriceChange> changes, java.util.List<String> missing) {
        StringBuilder text = new StringBuilder();
        if (count == 0) {
            text.append("Nenhuma assinatura cobrou nesta fatura.");
        } else {
            text.append(count == 1 ? "1 assinatura somou " : count + " assinaturas somaram ").append(money(total))
                    .append(" nesta fatura (").append(money(annualCost)).append(" por ano).");
        }
        if (!changes.isEmpty()) {
            text.append(changes.size() == 1 ? " Mudou de valor: " : " Mudaram de valor: ")
                    .append(String.join(", ", changes.stream().map(c -> c.name() + " (" + (c.percent().signum() > 0 ? "+" : "")
                            + c.percent().stripTrailingZeros().toPlainString().replace('.', ',') + "%)").toList()))
                    .append(".");
        }
        if (!missing.isEmpty()) {
            text.append(" Sem cobrança nesta fatura: ").append(String.join(", ", missing))
                    .append(missing.size() == 1 ? " (pode ter sido cancelada)." : " (podem ter sido canceladas).");
        }
        return new Text("Suas assinaturas na fatura de " + month(referenceMonth), text.toString());
    }

    /** "R$ 39,90"; em moeda estrangeira, "USD 10,00". */
    private static String inCurrency(BigDecimal amount, String currency) {
        return currency == null || "BRL".equalsIgnoreCase(currency) ? money(amount)
                : money(amount).replace("R$", currency.toUpperCase(Locale.ROOT));
    }

    /** Sem fatura de transição ({@code transitionMonth} nulo): só os dias novos. */
    public static Text dueDayChanged(int dueDay, int closingDay, String transitionMonth, LocalDate transitionDueDate,
                                     Long transitionDays) {
        String days = "Suas faturas passam a vencer todo dia " + dueDay + " e a fechar no dia " + closingDay + ".";
        if (transitionMonth == null) return new Text("Vencimento da fatura alterado", days);
        return new Text("Vencimento da fatura alterado", days + " A de " + month(transitionMonth)
                + " é a de transição: vence em " + transitionDueDate.format(DATE) + ", com " + transitionDays
                + " dias de compras.");
    }

    public static Text limitOffered(BigDecimal offeredLimit, java.time.LocalDateTime expiresAt) {
        return new Text("Seu limite pode aumentar", "Pelo seu histórico de pagamentos em dia, o limite do seu cartão "
                + "pode ir para " + money(offeredLimit) + ". Aceite pelo app até "
                + expiresAt.toLocalDate().format(DATE) + ".");
    }

    public static Text cardReissued(String lastDigits, boolean oldNumberCancelled) {
        String old = oldNumberCancelled
                ? "O cartão antigo já foi cancelado; seus cartões virtuais continuam funcionando."
                : "O cartão antigo continua funcionando até você desbloquear o novo.";
        return new Text("Seu cartão novo está a caminho", "Enviamos a 2ª via do seu cartão (final " + lastDigits
                + "). Quando chegar, desbloqueie pelo app com os 4 últimos dígitos. " + old + " Limite e faturas não mudam.");
    }

    public static Text disputeResolved(String description, BigDecimal amount, boolean accepted, String note,
                                       String reversalMonth, BigDecimal interestRefunded) {
        if (accepted) {
            String refund = interestRefunded != null && interestRefunded.signum() > 0
                    ? " Também devolvemos " + money(interestRefunded) + " de juros e encargos que essa compra gerou, "
                    + "como crédito na sua fatura."
                    : "";
            return new Text("Contestação aceita", "Sua contestação de \"" + description + "\" foi aceita: o valor de "
                    + money(amount) + " não será cobrado." + refund);
        }
        String where = reversalMonth == null ? "" : " na fatura de " + month(reversalMonth);
        return new Text("Contestação negada", "Sua contestação de \"" + description + "\" foi negada (" + note
                + "). O valor de " + money(amount) + " volta a ser cobrado" + where + ".");
    }

    public static Text invoiceFinanced(String referenceMonth, int installments, BigDecimal installmentAmount,
                                       BigDecimal total, boolean automatic) {
        String body = "A fatura de " + month(referenceMonth) + " foi parcelada em " + installments + "x de "
                + money(installmentAmount) + " (total " + money(total) + "). As parcelas vêm nas próximas faturas.";
        return automatic
                ? new Text("Sua fatura foi parcelada", "O saldo do rotativo não foi pago e, pela regra do Banco Central, "
                        + "não pode continuar no rotativo. " + body)
                : new Text("Parcelamento contratado", body);
    }

    public static Text autoDebitFailed(String referenceMonth, String reason) {
        return new Text("Não conseguimos pagar sua fatura", "O débito automático da fatura de " + month(referenceMonth)
                + " não passou (" + reason + "). Vamos tentar de novo amanhã, ou você pode pagar pelo app.");
    }

    /** Alerta de segurança: o texto tem que dizer o que fazer se não foi o cliente. */
    public static Text passwordChanged(boolean viaRecovery) {
        return new Text("Sua senha foi alterada",
                (viaRecovery ? "Sua senha foi redefinida pelo link de recuperação e todos os dispositivos foram desconectados."
                        : "Sua senha foi alterada e os outros dispositivos foram desconectados.")
                        + " Se não foi você, fale com o atendimento agora.");
    }

    public static Text limitIncreaseRequested(String limitType, String limitLabel, BigDecimal requestedAmount,
                                              java.time.LocalDateTime effectiveAt) {
        String when = effectiveAt.format(java.time.format.DateTimeFormatter.ofPattern("dd/MM 'às' HH:mm"));
        if ("PIX_NIGHT_START".equals(limitType)) {
            return new Text("Pedido para mudar a janela noturna do PIX", "Recebemos o pedido para a janela noturna do PIX"
                    + " começar às " + requestedAmount.intValue() + "h. Por segurança, isso passa a valer em " + when
                    + ". Se não foi você, cancele o pedido no app e troque a senha.");
        }
        return new Text("Pedido de aumento de limite", "Recebemos o pedido para aumentar o seu " + limitLabel + " para "
                + money(requestedAmount) + ". Por segurança, ele passa a valer em " + when
                + ". Se não foi você, cancele o pedido no app e troque a senha.");
    }

    public static Text newDeviceLogin(String userAgent, java.time.Instant at) {
        String when = at == null ? "" : " em " + java.time.format.DateTimeFormatter.ofPattern("dd/MM 'às' HH:mm")
                .withZone(java.time.ZoneId.of("America/Sao_Paulo")).format(at);
        String device = userAgent == null || userAgent.isBlank() ? "um dispositivo novo" : "um dispositivo novo (" + userAgent + ")";
        return new Text("Novo dispositivo conectado", "Sua conta foi acessada de " + device + when
                + ", depois da confirmação pelo código enviado por SMS. Se não foi você, troque a senha e fale com o atendimento agora.");
    }

    public static Text boletoReceived(String payerName, BigDecimal paidAmount, boolean viaClearing) {
        return new Text("Boleto pago", payerName + " pagou o boleto de " + money(paidAmount)
                + (viaClearing ? " em outro banco" : "") + ". O dinheiro já está na sua conta.");
    }

    public static Text boletoPaymentMade(BigDecimal paidAmount, String beneficiaryName) {
        return new Text("Boleto pago com sucesso", "Você pagou " + money(paidAmount)
                + (beneficiaryName != null ? " para " + beneficiaryName : "") + ". Guarde o comprovante no app.");
    }

    public static Text savingsGoalReached(String boxName, BigDecimal goalAmount) {
        return new Text("Meta alcançada! 🎉",
                "Sua caixinha \"" + boxName + "\" chegou a " + money(goalAmount) + ". O dinheiro continua rendendo.");
    }

    static String money(BigDecimal amount) {
        // NumberFormat usa espaço não separável depois do "R$"; troca por espaço comum para push/e-mail
        return NumberFormat.getCurrencyInstance(PT_BR).format(amount).replace(' ', ' ');
    }

    private static String month(String referenceMonth) {
        return YearMonth.parse(referenceMonth).format(MONTH);
    }
}
