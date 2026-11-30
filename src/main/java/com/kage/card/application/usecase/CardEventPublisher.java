package com.kage.card.application.usecase;

import com.kage.card.domain.entity.CardPlastic;
import com.kage.card.domain.entity.Dispute;
import com.kage.card.domain.entity.Invoice;
import com.kage.shared.domain.valueobject.Money;

import java.time.LocalDateTime;
import java.util.UUID;

/** Porta de saída dos eventos da fatura. A implementação grava no outbox. */
public interface CardEventPublisher {

    /** Chamar dentro da transação do fechamento. */
    void publishInvoiceClosed(Invoice invoice);

    /** Fatura quitada. Chamar dentro da transação do pagamento. */
    void publishInvoicePaid(Invoice invoice);

    /** Pagamento parcial: ainda sobra saldo devedor. Chamar dentro da transação do pagamento. */
    void publishInvoicePartiallyPaid(Invoice invoice, Money amountPaid);

    /** O saldo de {@code from} foi para {@code to} com encargos. Chamar dentro da transação do fechamento. */
    void publishInvoiceRolledOver(Invoice from, Invoice to, Money carried, Money charges, boolean late);

    /**
     * Fatura parcelada (pelo cliente ou automaticamente, pela regra do Bacen). Chamar dentro da
     * transação do parcelamento.
     */
    void publishInvoiceFinanced(Invoice invoice, int installments, Money installmentAmount, Money total, boolean automatic);

    /**
     * O débito automático no vencimento não passou. Abre transação própria se não houver uma: a do
     * pagamento já sofreu rollback quando a falha aparece.
     */
    void publishAutoDebitFailed(UUID cardId, String referenceMonth, String reason);

    /** Compra contestada: a cobrança dela está suspensa. Chamar dentro da transação da abertura. */
    void publishDisputeOpened(Dispute dispute);

    /** Contestação procedente ou negada. Chamar dentro da transação da resolução. */
    void publishDisputeResolved(Dispute dispute);

    /**
     * 2ª via a caminho. {@code oldNumberCancelled}: perda, roubo ou fraude (o antigo já não funciona).
     * Chamar dentro da transação do pedido.
     */
    void publishCardReissued(CardPlastic plastic, boolean oldNumberCancelled);

    /**
     * Compra aprovada (não é chamada na retentativa idempotente). Chamar dentro da transação da compra.
     *
     * @param virtualCardNickname compra com cartão virtual: o nome dele; nulo = físico
     */
    void publishPurchaseApproved(UUID cardId, UUID purchaseId, String description, Money amount, int installments,
                                 Money installmentAmount, Money availableLimit, String virtualCardNickname);

    /**
     * Compra recusada por regra de negócio (limite, cartão bloqueado, virtual expirado...). Abre
     * transação própria: a da compra já sofreu rollback quando a recusa aparece.
     */
    void publishPurchaseDeclined(UUID cardId, String description, Money amount, String reason, String virtualCardNickname);

    /**
     * Como {@link #publishPurchaseDeclined(UUID, String, Money, String, String)}, para compra em moeda
     * estrangeira: {@code amount} está em {@code currency} (nulo = reais).
     */
    default void publishPurchaseDeclined(UUID cardId, String description, Money amount, String reason,
                                         String virtualCardNickname, String currency) {
        publishPurchaseDeclined(cardId, description, amount, reason, virtualCardNickname);
    }

    /**
     * Cashback creditado na fatura seguinte ou na conta ({@code destination}: INVOICE ou ACCOUNT).
     * Chamar dentro da transação do pagamento.
     */
    void publishCashbackEarned(UUID cardId, String referenceMonth, Money amount, String destination);

    /**
     * Uso do limite atingiu uma faixa ({@code threshold}: 80 ou 100) nesta fatura. Chamar dentro da
     * transação da compra.
     *
     * @param usagePercent percentual em uso agora (pode passar da faixa)
     */
    void publishLimitUsageAlert(UUID cardId, String referenceMonth, int threshold, int usagePercent, Money usedLimit,
                                Money creditLimit, Money approvedLimit, Money availableLimit);

    /**
     * Gasto de uma categoria atingiu uma faixa do orçamento ({@code threshold}: 80 ou 100) nesta fatura.
     * Chamar dentro da transação da compra.
     *
     * @param usagePercent percentual do orçamento gasto agora (pode passar da faixa)
     */
    void publishCategoryBudgetAlert(UUID cardId, String referenceMonth, String category, String categoryLabel,
                                    int threshold, int usagePercent, Money budget, java.math.BigDecimal spent);

    /**
     * A cobrança mais recente de uma assinatura veio com valor diferente da anterior. Chamar dentro da
     * transação da compra.
     *
     * @param currency   moeda do estabelecimento ({@code from}/{@code to} nela); "BRL" em reais
     * @param percent    variação sobre o valor antigo (negativo = baixou)
     * @param annualCost 12 × a cobrança nova em reais (com IOF, se internacional)
     */
    void publishSubscriptionPriceChanged(UUID cardId, UUID subscriptionId, String name, String currency,
                                         java.math.BigDecimal from, java.math.BigDecimal to, java.math.BigDecimal percent,
                                         java.math.BigDecimal annualCost);

    /**
     * O Kage acabou de reconhecer uma assinatura (a 2ª cobrança igual). Chamar dentro da transação da compra.
     *
     * @param amount     na moeda do estabelecimento ({@code currency}; "BRL" em reais)
     * @param annualCost 12 × a cobrança em reais (com IOF, se internacional)
     */
    void publishSubscriptionDetected(UUID cardId, UUID subscriptionId, String name, String currency,
                                     java.math.BigDecimal amount, java.math.BigDecimal annualCost,
                                     java.time.LocalDate nextChargeDate);

    /**
     * A próxima cobrança de uma assinatura deve vir em {@code daysLeft} dias (0 = hoje). Chamar dentro da
     * transação da rodada do cartão.
     *
     * @param amount na moeda do estabelecimento; {@code cost} é a última cobrança em reais (com IOF)
     */
    void publishSubscriptionUpcoming(UUID cardId, UUID subscriptionId, String name, String currency,
                                     java.math.BigDecimal amount, java.math.BigDecimal cost,
                                     java.time.LocalDate chargeDate, int daysLeft);

    /**
     * A pausa da assinatura acabou: o virtual exclusivo voltou a aceitar as cobranças. Chamar dentro da
     * transação que o desbloqueou.
     */
    void publishSubscriptionResumed(UUID cardId, UUID subscriptionId, String name, UUID virtualCardId);

    /**
     * Uma assinatura nova ou um reajuste fez o total mensal das assinaturas passar do teto (ou subir, já
     * acima dele). Chamar dentro da transação da compra.
     *
     * @param increase     quanto o total do mês subiu, em reais
     * @param monthlyTotal o total de agora; {@code cap} o teto
     * @param suggestion   qual assinatura pausar ou cancelar para voltar ao teto; nula se não há
     */
    void publishSubscriptionCapExceeded(UUID cardId, UUID subscriptionId, String name, boolean newSubscription,
                                        java.math.BigDecimal increase, java.math.BigDecimal monthlyTotal,
                                        java.math.BigDecimal cap, CardSubscriptions.Suggestion suggestion);

    /** Resumo das assinaturas da fatura que fechou. Chamar dentro da transação do fechamento. */
    void publishSubscriptionSummary(CardSubscriptions.Summary summary);

    /** Quanto deixou de pagar na fatura que fechou, pausando e cancelando assinaturas. Na transação do fechamento. */
    void publishSubscriptionSavings(CardSubscriptions.InvoiceSavings savings);

    /**
     * Dia de vencimento trocado. {@code transitionMonth}, {@code transitionDueDate} e
     * {@code transitionDays} são nulos quando não havia fatura aberta. Chamar dentro da transação da troca.
     */
    void publishDueDayChanged(UUID cardId, int dueDay, int closingDay, String transitionMonth,
                              java.time.LocalDate transitionDueDate, Long transitionDays);

    /** Oferta de aumento de limite. Chamar dentro da transação da análise. */
    void publishLimitOffered(UUID cardId, UUID offerId, Money offeredLimit, LocalDateTime expiresAt);
}
