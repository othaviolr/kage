package com.kage.card.application.usecase;

import com.kage.card.domain.entity.Dispute;
import com.kage.card.domain.entity.Invoice;
import com.kage.card.domain.enums.DisputeStatus;
import com.kage.card.domain.repository.CardRepository;
import com.kage.card.domain.repository.DisputeRepository;
import com.kage.card.domain.repository.InternationalPurchaseRepository;
import com.kage.card.domain.repository.InvoiceRepository;
import com.kage.card.domain.repository.SubscriptionDismissalRepository;
import com.kage.card.domain.service.InternationalPurchasePolicy;
import com.kage.card.domain.service.SubscriptionPolicy;
import com.kage.card.domain.valueobject.InvoiceItem;
import com.kage.shared.domain.DomainTime;
import com.kage.shared.domain.exception.NotFoundException;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Assinaturas no cartão: as cobranças que se repetem todo mês ({@link SubscriptionPolicy}), com o custo
 * mensal e anual, a próxima cobrança esperada e a última mudança de valor. Quando uma assinatura vem
 * com valor diferente da cobrança anterior, um aviso. O cliente pode dizer que um estabelecimento não é
 * assinatura (some da lista e não avisa mais) e desfazer.
 *
 * Fica de fora: compras parceladas, e compras contestadas (em análise ou procedentes) — não foram
 * cobradas de verdade.
 */
public class CardSubscriptions {

    public enum Status {
        /** Cobrou há até {@value SubscriptionPolicy#INACTIVE_AFTER_DAYS} dias. */
        ACTIVE,
        /** Sem cobrança há mais tempo: parece cancelada. */
        INACTIVE
    }

    /** Cobrança da assinatura: {@code amount} na moeda do estabelecimento, {@code cost} em reais com IOF. */
    public record Charge(UUID purchaseId, LocalDate date, String currency, BigDecimal amount, BigDecimal cost) {}

    /**
     * @param currency        moeda em que o estabelecimento cobra; {@code amount} é o valor atual nela
     * @param monthlyCost     a última cobrança em reais (com IOF, se internacional)
     * @param annualCost      12 × {@code monthlyCost}
     * @param nextChargeDate  quando a próxima deve vir; nula se a assinatura parece cancelada
     * @param lastPriceChange a mudança de valor mais recente; nula se nunca mudou
     * @param dismissed       o cliente disse que não é assinatura (não entra nos totais nem avisa)
     */
    public record Item(UUID id, String name, String currency, BigDecimal amount, BigDecimal monthlyCost,
                       BigDecimal annualCost, String status, LocalDate firstChargeDate, LocalDate lastChargeDate,
                       LocalDate nextChargeDate, SubscriptionPolicy.PriceChange lastPriceChange, boolean dismissed,
                       List<Charge> charges) {}

    /** Totais só das ativas e não dispensadas. */
    public record Output(UUID cardId, List<Item> subscriptions, int activeCount, BigDecimal monthlyTotal,
                         BigDecimal annualTotal) {}

    private final CardRepository cardRepository;
    private final InvoiceRepository invoiceRepository;
    private final InternationalPurchaseRepository internationalPurchases;
    private final DisputeRepository disputes;
    private final SubscriptionDismissalRepository dismissals;
    private final CardEventPublisher eventPublisher;

    public CardSubscriptions(CardRepository cardRepository, InvoiceRepository invoiceRepository,
                             InternationalPurchaseRepository internationalPurchases, DisputeRepository disputes,
                             SubscriptionDismissalRepository dismissals, CardEventPublisher eventPublisher) {
        this.cardRepository = cardRepository;
        this.invoiceRepository = invoiceRepository;
        this.internationalPurchases = internationalPurchases;
        this.disputes = disputes;
        this.dismissals = dismissals;
        this.eventPublisher = eventPublisher;
    }

    /** Ativas primeiro, as mais caras antes; as dispensadas no fim. */
    public Output list(UUID cardId) {
        requireCard(cardId);
        LocalDate today = DomainTime.today();
        Set<String> dismissed = dismissals.findByCardId(cardId);
        List<Item> items = SubscriptionPolicy.detect(charges(cardId)).stream()
                .map(d -> item(cardId, d, today, dismissed.contains(d.key())))
                .sorted(Comparator.comparing(Item::dismissed)
                        .thenComparing(i -> !Status.ACTIVE.name().equals(i.status()))
                        .thenComparing(Item::monthlyCost, Comparator.reverseOrder())
                        .thenComparing(Item::name))
                .toList();
        List<Item> counted = items.stream()
                .filter(i -> !i.dismissed() && Status.ACTIVE.name().equals(i.status())).toList();
        BigDecimal monthly = counted.stream().map(Item::monthlyCost).reduce(BigDecimal.ZERO, BigDecimal::add);
        return new Output(cardId, items, counted.size(), monthly, monthly.multiply(BigDecimal.valueOf(12)));
    }

    public Item get(UUID cardId, UUID subscriptionId) {
        requireCard(cardId);
        SubscriptionPolicy.Detected detected = find(cardId, subscriptionId);
        return item(cardId, detected, DomainTime.today(), dismissals.isDismissed(cardId, detected.key()));
    }

    /** "Não é assinatura": some dos totais e não avisa mais mudança de valor. Repetir não dá erro. */
    public Item dismiss(UUID cardId, UUID subscriptionId) {
        requireCard(cardId);
        SubscriptionPolicy.Detected detected = find(cardId, subscriptionId);
        dismissals.dismiss(cardId, detected.key(), DomainTime.now());
        return item(cardId, detected, DomainTime.today(), true);
    }

    /** Desfaz o {@link #dismiss}. */
    public Item restore(UUID cardId, UUID subscriptionId) {
        requireCard(cardId);
        SubscriptionPolicy.Detected detected = find(cardId, subscriptionId);
        dismissals.restore(cardId, detected.key());
        return item(cardId, detected, DomainTime.today(), false);
    }

    /**
     * Depois de uma compra aprovada: se ela é a cobrança mais recente de uma assinatura e veio com valor
     * diferente da anterior, avisa. Chamar dentro da transação da compra (a compra já gravada).
     */
    public void afterPurchase(UUID cardId, UUID purchaseId) {
        List<SubscriptionPolicy.Charge> all = charges(cardId);
        SubscriptionPolicy.Charge charge = all.stream().filter(c -> c.purchaseId().equals(purchaseId)).findFirst()
                .orElse(null);
        if (charge == null) return; // parcelada
        String key = SubscriptionPolicy.merchantKey(charge.description());
        if (key == null) return;
        List<SubscriptionPolicy.Charge> sameMerchant = all.stream()
                .filter(c -> key.equals(SubscriptionPolicy.merchantKey(c.description()))).toList();
        SubscriptionPolicy.Detected detected = SubscriptionPolicy.detectOne(key, sameMerchant).orElse(null);
        if (detected == null || !detected.last().purchaseId().equals(purchaseId)) return;
        SubscriptionPolicy.PriceChange change = detected.latestChange().orElse(null);
        if (change == null || dismissals.isDismissed(cardId, key)) return;
        BigDecimal monthly = charge.cost();
        eventPublisher.publishSubscriptionPriceChanged(cardId, idOf(cardId, key), detected.name(), change.currency(),
                change.from(), change.to(), change.percent(), monthly.multiply(BigDecimal.valueOf(12)));
    }

    /** Id estável: o mesmo estabelecimento no mesmo cartão é sempre a mesma assinatura. */
    static UUID idOf(UUID cardId, String key) {
        return UUID.nameUUIDFromBytes(("SUBSCRIPTION:" + cardId + ":" + key).getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    private SubscriptionPolicy.Detected find(UUID cardId, UUID subscriptionId) {
        return SubscriptionPolicy.detect(charges(cardId)).stream()
                .filter(d -> idOf(cardId, d.key()).equals(subscriptionId)).findFirst()
                .orElseThrow(() -> new NotFoundException("Assinatura não encontrada"));
    }

    private Item item(UUID cardId, SubscriptionPolicy.Detected d, LocalDate today, boolean dismissed) {
        SubscriptionPolicy.Charge last = d.last();
        boolean active = d.activeOn(today);
        List<Charge> history = new ArrayList<>();
        for (SubscriptionPolicy.Charge c : d.charges()) {
            history.add(new Charge(c.purchaseId(), c.chargedAt().toLocalDate(), c.currency(), c.amount(), c.cost()));
        }
        return new Item(idOf(cardId, d.key()), d.name(), last.currency(), last.amount(), last.cost(),
                last.cost().multiply(BigDecimal.valueOf(12)), (active ? Status.ACTIVE : Status.INACTIVE).name(),
                d.charges().get(0).chargedAt().toLocalDate(), last.chargedAt().toLocalDate(),
                active ? d.nextChargeDate() : null, d.lastPriceChange().orElse(null), dismissed, List.copyOf(history));
    }

    /** As compras à vista do cartão que valeram: sem parceladas e sem as contestadas (em análise ou procedentes). */
    private List<SubscriptionPolicy.Charge> charges(UUID cardId) {
        Set<UUID> disputed = disputes.findByCardId(cardId).stream()
                .filter(d -> d.status() != DisputeStatus.REJECTED).map(Dispute::purchaseId).collect(Collectors.toSet());
        Map<UUID, InternationalPurchasePolicy.Quote> quotes = internationalPurchases.findByCardId(cardId);
        List<SubscriptionPolicy.Charge> charges = new ArrayList<>();
        for (Invoice invoice : invoiceRepository.findByCardId(cardId)) {
            for (InvoiceItem item : invoice.getItems()) {
                if (!item.isPurchase() || item.installmentCount() == null || item.installmentCount() != 1) continue;
                if (disputed.contains(item.purchaseId())) continue;
                InternationalPurchasePolicy.Quote quote = quotes.get(item.purchaseId());
                if (quote == null) {
                    charges.add(new SubscriptionPolicy.Charge(item.purchaseId(), item.description(), item.purchasedAt(),
                            "BRL", item.amount().amount(), item.amount().amount()));
                } else {
                    // em moeda estrangeira a descrição leva a cotação: "Netflix (USD 10,00 a R$ 5,7200)"
                    String description = "BRL".equals(quote.currency()) ? item.description()
                            : item.description().replaceFirst("\\s*\\([^()]*\\)\\s*$", "");
                    charges.add(new SubscriptionPolicy.Charge(item.purchaseId(), description, item.purchasedAt(),
                            quote.currency(), quote.foreignAmount(), quote.total()));
                }
            }
        }
        return charges;
    }

    private void requireCard(UUID cardId) {
        cardRepository.findById(cardId).orElseThrow(() -> new NotFoundException("Cartão não encontrado"));
    }
}
