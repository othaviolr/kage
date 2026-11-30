package com.kage.card.infrastructure.messaging;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/** Eventos publicados no card.exchange. */
public final class CardEvents {

    private CardEvents() {
    }

    public static final String EXCHANGE = "card.exchange";
    public static final String INVOICE_CLOSED = "card.invoice.closed";
    public static final String INVOICE_PAID = "card.invoice.paid";
    public static final String AUTO_DEBIT_FAILED = "card.invoice.auto-debit-failed";
    public static final String INVOICE_PARTIALLY_PAID = "card.invoice.partially-paid";
    public static final String INVOICE_ROLLED_OVER = "card.invoice.rolled-over";
    public static final String INVOICE_FINANCED = "card.invoice.financed";
    public static final String DISPUTE_OPENED = "card.dispute.opened";
    public static final String DISPUTE_RESOLVED = "card.dispute.resolved";
    public static final String CARD_REISSUED = "card.reissued";
    public static final String PURCHASE_APPROVED = "card.purchase.approved";
    public static final String PURCHASE_DECLINED = "card.purchase.declined";
    public static final String LIMIT_OFFERED = "card.limit.offered";
    public static final String CASHBACK_EARNED = "card.cashback.earned";
    public static final String LIMIT_USAGE_ALERT = "card.limit.usage-alert";
    public static final String BUDGET_ALERT = "card.budget.alert";
    public static final String DUE_DAY_CHANGED = "card.due-day.changed";
    public static final String SUBSCRIPTION_PRICE_CHANGED = "card.subscription.price-changed";
    public static final String SUBSCRIPTION_DETECTED = "card.subscription.detected";
    public static final String SUBSCRIPTION_UPCOMING = "card.subscription.upcoming";
    public static final String SUBSCRIPTION_SUMMARY = "card.subscription.summary";
    public static final String SUBSCRIPTION_RESUMED = "card.subscription.resumed";
    public static final String SUBSCRIPTION_SAVINGS = "card.subscription.savings";
    public static final String SUBSCRIPTION_CAP_EXCEEDED = "card.subscription.cap-exceeded";

    /** @param increase quanto o total do mês subiu (reais); {@code monthlyTotal} o total de agora */
    public record SubscriptionCapExceededEvent(UUID cardId, UUID subscriptionId, String name, boolean newSubscription,
                                               BigDecimal increase, BigDecimal monthlyTotal, BigDecimal cap,
                                               CapSuggestion suggestion, Instant occurredAt) {}

    /** Qual assinatura pausar ou cancelar para voltar ao teto ({@code totalAfter} = o total sem ela). */
    public record CapSuggestion(UUID subscriptionId, String name, BigDecimal monthlyCost, BigDecimal totalAfter,
                                boolean withinCap, boolean canPause) {}

    /** @param reason PAUSED ou CANCELLED */
    public record SubscriptionSaved(String name, String reason, BigDecimal amount) {}

    /** @param savedInYear o que já economizou no ano da fatura */
    public record SubscriptionSavingsEvent(UUID cardId, String referenceMonth, BigDecimal saved,
                                           java.util.List<SubscriptionSaved> subscriptions, int year,
                                           BigDecimal savedInYear, Instant occurredAt) {}

    public record SubscriptionResumedEvent(UUID cardId, UUID subscriptionId, String name, UUID virtualCardId,
                                           Instant occurredAt) {}

    public record SubscriptionSummaryChange(String name, String currency, BigDecimal from, BigDecimal to,
                                            BigDecimal percent) {}

    /** @param missing nomes das que cobraram na fatura anterior e não nesta */
    public record SubscriptionSummaryEvent(UUID cardId, String referenceMonth, int count, BigDecimal total,
                                           BigDecimal annualCost, java.util.List<SubscriptionSummaryChange> changes,
                                           java.util.List<String> missing, Instant occurredAt) {}

    /** @param amount na moeda {@code currency} ("BRL" em reais); {@code annualCost} em reais */
    public record SubscriptionDetectedEvent(UUID cardId, UUID subscriptionId, String name, String currency,
                                            BigDecimal amount, BigDecimal annualCost, LocalDate nextChargeDate,
                                            Instant occurredAt) {}

    /** @param daysLeft 0 = hoje; {@code cost} é a última cobrança em reais (com IOF) */
    public record SubscriptionUpcomingEvent(UUID cardId, UUID subscriptionId, String name, String currency,
                                            BigDecimal amount, BigDecimal cost, LocalDate chargeDate, int daysLeft,
                                            Instant occurredAt) {}

    /** @param currency moeda de {@code from}/{@code to} ("BRL" em reais); {@code annualCost} em reais */
    public record SubscriptionPriceChangedEvent(UUID cardId, UUID subscriptionId, String name, String currency,
                                                BigDecimal from, BigDecimal to, BigDecimal percent,
                                                BigDecimal annualCost, Instant occurredAt) {}

    /** @param transitionMonth fatura de transição; nula (com as outras duas) se não havia fatura aberta */
    public record DueDayChangedEvent(UUID cardId, int dueDay, int closingDay, String transitionMonth,
                                     LocalDate transitionDueDate, Long transitionDays, Instant occurredAt) {}

    /** @param threshold faixa atingida (80 ou 100); {@code usagePercent} é o uso de agora */
    public record LimitUsageAlertEvent(UUID cardId, String referenceMonth, int threshold, int usagePercent,
                                       BigDecimal usedLimit, BigDecimal creditLimit, BigDecimal approvedLimit,
                                       BigDecimal availableLimit, Instant occurredAt) {}

    /** @param threshold faixa do orçamento atingida (80 ou 100); {@code usagePercent} é o de agora */
    public record CategoryBudgetAlertEvent(UUID cardId, String referenceMonth, String category, String categoryLabel,
                                           int threshold, int usagePercent, BigDecimal budget, BigDecimal spent,
                                           Instant occurredAt) {}

    /** @param referenceMonth fatura que rendeu o cashback (ele entra na seguinte) */
    public record CashbackEarnedEvent(UUID cardId, String referenceMonth, BigDecimal amount, String destination,
                                      Instant occurredAt) {}

    public record LimitOfferedEvent(UUID cardId, UUID offerId, BigDecimal offeredLimit, java.time.LocalDateTime expiresAt,
                                    Instant occurredAt) {}

    /** @param virtualCardNickname compra com cartão virtual: o nome dele; nulo = físico */
    public record PurchaseApprovedEvent(UUID cardId, UUID purchaseId, String description, BigDecimal amount,
                                        int installments, BigDecimal installmentAmount, BigDecimal availableLimit,
                                        String virtualCardNickname, Instant occurredAt) {}

    /** @param currency moeda do {@code amount} na compra internacional; nula = reais */
    public record PurchaseDeclinedEvent(UUID cardId, String description, BigDecimal amount, String reason,
                                        String virtualCardNickname, String currency, Instant occurredAt) {}

    /** @param oldNumberCancelled perda, roubo ou fraude: o plástico antigo já não funciona */
    public record CardReissuedEvent(UUID cardId, UUID plasticId, String lastDigits, String reason,
                                    boolean oldNumberCancelled, Instant occurredAt) {}

    /** @param creditMonth fatura que recebeu o crédito do que já tinha sido cobrado; nulo se nada tinha */
    public record DisputeOpenedEvent(UUID cardId, UUID disputeId, String description, BigDecimal amount,
                                     BigDecimal creditedAmount, String creditMonth, String reason, boolean cardBlocked,
                                     boolean virtualCardDeleted, Instant occurredAt) {}

    /** @param reversalMonth negada: fatura em que a compra volta a ser cobrada */
    public record DisputeResolvedEvent(UUID cardId, UUID disputeId, String description, BigDecimal amount,
                                       String status, String resolutionNote, String reversalMonth,
                                       BigDecimal interestRefunded, Instant occurredAt) {}

    /** @param automatic parcelado pela regra do Bacen (rotativo não pago por dois ciclos), não pelo cliente */
    public record InvoiceFinancedEvent(UUID cardId, UUID invoiceId, String referenceMonth, int installments,
                                       BigDecimal installmentAmount, BigDecimal total, boolean automatic,
                                       Instant occurredAt) {}

    public record InvoicePartiallyPaidEvent(UUID cardId, UUID invoiceId, String referenceMonth, BigDecimal amountPaid,
                                            BigDecimal remaining, BigDecimal minimumPayment, BigDecimal totalPaid,
                                            Instant occurredAt) {}

    /** @param late o cliente pagou menos que o mínimo: os encargos incluem multa e mora */
    public record InvoiceRolledOverEvent(UUID cardId, String fromReferenceMonth, String toReferenceMonth,
                                         BigDecimal carried, BigDecimal charges, boolean late, Instant occurredAt) {}

    public record InvoiceClosedEvent(UUID cardId, UUID invoiceId, String referenceMonth, BigDecimal total,
                                     LocalDate dueDate, Instant occurredAt) {}

    public record InvoicePaidEvent(UUID cardId, UUID invoiceId, String referenceMonth, BigDecimal amount,
                                   Instant occurredAt) {}

    public record InvoiceAutoDebitFailedEvent(UUID cardId, String referenceMonth, String reason, Instant occurredAt) {}
}
