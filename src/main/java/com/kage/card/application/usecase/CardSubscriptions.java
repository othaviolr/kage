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
import com.kage.card.domain.service.SubscriptionSavingsPolicy;
import com.kage.card.domain.valueobject.InvoiceItem;
import com.kage.shared.domain.DomainTime;
import com.kage.shared.domain.exception.BusinessRuleException;
import com.kage.shared.domain.exception.NotFoundException;
import com.kage.shared.domain.exception.ValidationException;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Assinaturas no cartão: as cobranças que se repetem todo mês ({@link SubscriptionPolicy}), com o custo
 * mensal e anual, a próxima cobrança esperada e a última mudança de valor. Avisos: quando o Kage
 * reconhece uma assinatura nova (a 2ª cobrança igual, um mês depois), quando ela vem com valor
 * diferente da anterior, e até {@value #REMIND_DAYS_BEFORE} dias antes da próxima cobrança esperada
 * ({@link #runReminders}, job diário). O cliente pode dizer que um estabelecimento não é assinatura
 * (some da lista e não avisa mais) e desfazer.
 *
 * Fica de fora: compras parceladas, e compras contestadas (em análise ou procedentes) — não foram
 * cobradas de verdade.
 */
public class CardSubscriptions {

    private static final org.slf4j.Logger logger = org.slf4j.LoggerFactory.getLogger(CardSubscriptions.class);

    /** O lembrete sai a partir de tantos dias antes da cobrança esperada (e no máximo uma vez por cobrança). */
    public static final int REMIND_DAYS_BEFORE = 3;

    /** Assinatura que mudou de valor na fatura: {@code from}/{@code to} na moeda dela. */
    public record SummaryChange(String name, String currency, BigDecimal from, BigDecimal to, BigDecimal percent) {}

    /**
     * Resumo das assinaturas de uma fatura que fechou.
     *
     * @param total      o que as assinaturas cobraram nela, em reais (com IOF)
     * @param annualCost 12 × a última cobrança de cada uma nela
     * @param missing    cobraram na fatura anterior e não nesta (podem ter sido canceladas)
     */
    public record Summary(UUID cardId, String referenceMonth, int count, BigDecimal total, BigDecimal annualCost,
                          List<SummaryChange> changes, List<String> missing) {}

    /** @param reminders lembretes enviados nesta rodada */
    public record RunOutput(LocalDate date, int cardsChecked, int reminders) {}

    /** @param resumed assinaturas que voltaram a aceitar cobranças nesta rodada */
    public record PauseRunOutput(LocalDate date, int pausesEnded, int resumed) {}

    /** Pausa de no máximo tantos dias (dá para pausar de novo depois). */
    public static final int MAX_PAUSE_DAYS = 180;

    public enum Status {
        /** Cobrou há até {@value SubscriptionPolicy#INACTIVE_AFTER_DAYS} dias. */
        ACTIVE,
        /** Sem cobrança há mais tempo: parece cancelada. */
        INACTIVE,
        /** O cliente pausou: o virtual exclusivo recusa as cobranças até {@code resumesOn}. */
        PAUSED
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
     * @param virtualCard     o cartão virtual exclusivo desta assinatura (vivo); nulo se não tem
     * @param name            o nome dado pelo cliente ou, sem ele, {@code defaultName}
     * @param defaultName     a descrição da 1ª cobrança da sequência
     * @param renamed         o cliente deu um nome
     * @param resumesOn       pausada (o virtual exclusivo bloqueado) e volta nesse dia; nulo = não está
     */
    public record Item(UUID id, String name, String defaultName, boolean renamed, String currency, BigDecimal amount, BigDecimal monthlyCost,
                       BigDecimal annualCost, String status, LocalDate firstChargeDate, LocalDate lastChargeDate,
                       LocalDate nextChargeDate, SubscriptionPolicy.PriceChange lastPriceChange, boolean dismissed,
                       List<Charge> charges, VirtualCards.Output virtualCard, LocalDate resumesOn) {}

    /**
     * Totais só das ativas e não dispensadas (pausada não conta: não está cobrando).
     *
     * @param cap o teto do total mensal; nulo = sem teto
     */
    public record Output(UUID cardId, List<Item> subscriptions, int activeCount, BigDecimal monthlyTotal,
                         BigDecimal annualTotal, Cap cap) {}

    public enum CapStatus {
        /** Abaixo de 80% do teto. */
        OK,
        /** De 80% até o teto. */
        WARNING,
        /** Passou do teto. */
        EXCEEDED
    }

    /**
     * Teto do total mensal das assinaturas.
     *
     * @param monthlyTotal o total de agora (o mesmo da lista: ativas e não dispensadas)
     * @param remaining    quanto ainda cabe (negativo = passou do teto)
     * @param usagePercent o total sobre o teto, arredondado para baixo
     * @param suggestion   passou do teto: qual assinatura pausar ou cancelar para voltar; nula dentro do teto
     */
    public record Cap(BigDecimal amount, BigDecimal monthlyTotal, BigDecimal remaining, int usagePercent, String status,
                      Suggestion suggestion) {}

    /**
     * A assinatura que, pausada ou cancelada, traz o total de volta para o teto — a mais barata que basta (a
     * que menos se perde); se nenhuma basta sozinha, a mais cara (a que mais aproxima).
     *
     * @param totalAfter o total do mês sem ela
     * @param withinCap  sem ela, o total fica dentro do teto
     * @param canPause   tem o cartão virtual exclusivo ativo: dá para pausar pelo app agora; sem ele, é criar o
     *                   virtual (e trocar no site) ou cancelar com o estabelecimento
     */
    public record Suggestion(UUID subscriptionId, String name, BigDecimal monthlyCost, BigDecimal totalAfter,
                             boolean withinCap, boolean canPause) {}

    /** Teto de até tanto por mês: evita valor digitado errado. */
    static final BigDecimal MAX_CAP = new BigDecimal("100000.00");

    private final CardRepository cardRepository;
    private final InvoiceRepository invoiceRepository;
    private final InternationalPurchaseRepository internationalPurchases;
    private final DisputeRepository disputes;
    private final SubscriptionDismissalRepository dismissals;
    private final CardEventPublisher eventPublisher;
    private final TransactionTemplate transactions;
    private final VirtualCards virtualCards;
    private final VirtualCardLimits virtualLimits;

    public CardSubscriptions(CardRepository cardRepository, InvoiceRepository invoiceRepository,
                             InternationalPurchaseRepository internationalPurchases, DisputeRepository disputes,
                             SubscriptionDismissalRepository dismissals, CardEventPublisher eventPublisher) {
        this(cardRepository, invoiceRepository, internationalPurchases, disputes, dismissals, eventPublisher, null, null,
                null);
    }

    /** @param transactions a rodada de lembretes grava cada cartão na própria transação */
    public CardSubscriptions(CardRepository cardRepository, InvoiceRepository invoiceRepository,
                             InternationalPurchaseRepository internationalPurchases, DisputeRepository disputes,
                             SubscriptionDismissalRepository dismissals, CardEventPublisher eventPublisher,
                             TransactionTemplate transactions, VirtualCards virtualCards,
                             VirtualCardLimits virtualLimits) {
        this.virtualLimits = virtualLimits;
        this.virtualCards = virtualCards;
        this.transactions = transactions;
        this.cardRepository = cardRepository;
        this.invoiceRepository = invoiceRepository;
        this.internationalPurchases = internationalPurchases;
        this.disputes = disputes;
        this.dismissals = dismissals;
        this.eventPublisher = eventPublisher;
    }

    static final int MAX_NAME = 40;

    /** Ativas primeiro, as mais caras antes; as dispensadas no fim. */
    public Output list(UUID cardId) {
        requireCard(cardId);
        LocalDate today = DomainTime.today();
        Set<String> dismissed = dismissals.findByCardId(cardId);
        Map<String, String> names = dismissals.namesOf(cardId);
        List<Item> items = detectAll(cardId).stream()
                .map(d -> item(cardId, d, today, dismissed.contains(d.key()), names.get(d.key())))
                .sorted(Comparator.comparing(Item::dismissed)
                        .thenComparing(i -> !Status.ACTIVE.name().equals(i.status()))
                        .thenComparing(Item::monthlyCost, Comparator.reverseOrder())
                        .thenComparing(Item::name))
                .toList();
        List<Item> counted = items.stream()
                .filter(i -> !i.dismissed() && Status.ACTIVE.name().equals(i.status())).toList();
        BigDecimal monthly = counted.stream().map(Item::monthlyCost).reduce(BigDecimal.ZERO, BigDecimal::add);
        return new Output(cardId, items, counted.size(), monthly, monthly.multiply(BigDecimal.valueOf(12)),
                dismissals.capOf(cardId).map(cap -> capOf(cap, monthly, counted)).orElse(null));
    }

    /** O teto do total mensal das assinaturas e quanto dele já está em uso. */
    public Cap cap(UUID cardId) {
        Output list = list(cardId);
        if (list.cap() == null) throw new NotFoundException("Sem teto para as assinaturas");
        return list.cap();
    }

    /**
     * Cria ou troca o teto do total mensal das assinaturas. Um teto abaixo do total de agora vale (sai como
     * EXCEEDED), sem aviso: o aviso é para quando uma assinatura nova ou um reajuste passa dele.
     */
    public Cap setCap(UUID cardId, BigDecimal amount) {
        if (amount == null || amount.signum() <= 0) throw new ValidationException("Teto deve ser maior que zero");
        if (amount.scale() > 2) throw new ValidationException("Teto com no máximo 2 casas decimais");
        if (amount.compareTo(MAX_CAP) > 0) throw new ValidationException("Teto de até R$ 100.000,00 por mês");
        requireCard(cardId);
        dismissals.saveCap(cardId, amount, DomainTime.now());
        return cap(cardId);
    }

    public void removeCap(UUID cardId) {
        requireCard(cardId);
        if (!dismissals.deleteCap(cardId)) throw new NotFoundException("Sem teto para as assinaturas");
    }

    /** @param counted as assinaturas que entram no total (ativas e não dispensadas) */
    static Cap capOf(BigDecimal cap, BigDecimal total, List<Item> counted) {
        int percent = total.signum() <= 0 ? 0
                : total.multiply(BigDecimal.valueOf(100)).divide(cap, 0, java.math.RoundingMode.DOWN).intValue();
        CapStatus status = total.compareTo(cap) > 0 ? CapStatus.EXCEEDED
                : percent >= 80 ? CapStatus.WARNING : CapStatus.OK;
        return new Cap(cap, total, cap.subtract(total), percent, status.name(),
                status == CapStatus.EXCEEDED ? suggest(counted, cap, total) : null);
    }

    /**
     * A mais barata que sozinha traz o total para o teto; nenhuma basta, a mais cara. Empate: a mais antiga
     * (cobra há mais tempo), depois o nome.
     */
    static Suggestion suggest(List<Item> counted, BigDecimal cap, BigDecimal total) {
        if (counted.isEmpty()) return null;
        BigDecimal over = total.subtract(cap);
        Comparator<Item> oldest = Comparator.comparing(Item::firstChargeDate).thenComparing(Item::name);
        Item chosen = counted.stream().filter(i -> i.monthlyCost().compareTo(over) >= 0)
                .min(Comparator.comparing(Item::monthlyCost).thenComparing(oldest))
                .orElseGet(() -> counted.stream()
                        .min(Comparator.comparing(Item::monthlyCost, Comparator.reverseOrder()).thenComparing(oldest))
                        .orElseThrow());
        BigDecimal after = total.subtract(chosen.monthlyCost());
        boolean canPause = chosen.virtualCard() != null && "ACTIVE".equals(chosen.virtualCard().status());
        return new Suggestion(chosen.id(), chosen.name(), chosen.monthlyCost(), after, after.compareTo(cap) <= 0, canPause);
    }

    public Item get(UUID cardId, UUID subscriptionId) {
        requireCard(cardId);
        SubscriptionPolicy.Detected detected = find(cardId, subscriptionId);
        return item(cardId, detected);
    }

    /** O cliente dá um nome à assinatura (vale na lista, nos avisos e no cartão virtual exclusivo, já criado ou não). */
    @org.springframework.transaction.annotation.Transactional
    public Item rename(UUID cardId, UUID subscriptionId, String name) {
        requireCard(cardId);
        if (name == null || name.isBlank()) throw new ValidationException("Informe o nome da assinatura");
        String clean = name.strip().replaceAll("\\s+", " ");
        if (clean.length() > MAX_NAME) throw new ValidationException("Nome da assinatura com até " + MAX_NAME + " caracteres");
        SubscriptionPolicy.Detected detected = find(cardId, subscriptionId);
        dismissals.rename(cardId, detected.key(), clean, DomainTime.now());
        if (virtualCards != null) virtualCards.renameForMerchant(cardId, detected.key(), clean); // o virtual acompanha
        return item(cardId, detected);
    }

    /** Volta ao nome da 1ª cobrança (o cartão virtual exclusivo também). */
    @org.springframework.transaction.annotation.Transactional
    public Item resetName(UUID cardId, UUID subscriptionId) {
        requireCard(cardId);
        SubscriptionPolicy.Detected detected = find(cardId, subscriptionId);
        if (!dismissals.clearName(cardId, detected.key())) throw new NotFoundException("A assinatura não foi renomeada");
        if (virtualCards != null) virtualCards.renameForMerchant(cardId, detected.key(), detected.name());
        return item(cardId, detected);
    }

    private Item item(UUID cardId, SubscriptionPolicy.Detected detected) {
        return item(cardId, detected, DomainTime.today(), dismissals.isDismissed(cardId, detected.key()),
                dismissals.namesOf(cardId).get(detected.key()));
    }

    /** O nome que o cliente deu ou, sem ele, o da 1ª cobrança. */
    private String nameOf(UUID cardId, SubscriptionPolicy.Detected detected) {
        String custom = dismissals.namesOf(cardId).get(detected.key());
        return custom != null ? custom : detected.name();
    }

    /** "Não é assinatura": some dos totais e não avisa mais mudança de valor. Repetir não dá erro. */
    public Item dismiss(UUID cardId, UUID subscriptionId) {
        requireCard(cardId);
        SubscriptionPolicy.Detected detected = find(cardId, subscriptionId);
        dismissals.dismiss(cardId, detected.key(), DomainTime.now());
        return item(cardId, detected);
    }

    /**
     * Cartão virtual exclusivo da assinatura: o cliente troca a forma de pagamento lá por ele, e então só
     * esse estabelecimento consegue cobrar no número — e apagá-lo ({@link #deleteVirtualCard}) cancela a
     * assinatura de vez. Devolve os dados do virtual (número, CVV, validade) para cadastrar no site.
     */
    public VirtualCards.Details createVirtualCard(UUID cardId, UUID subscriptionId) {
        return createVirtualCard(cardId, subscriptionId, null);
    }

    /** @param monthlyLimit teto por fatura do virtual (nulo = sem teto): um reajuste acima dele é recusado */
    @org.springframework.transaction.annotation.Transactional
    public VirtualCards.Details createVirtualCard(UUID cardId, UUID subscriptionId, BigDecimal monthlyLimit) {
        requireVirtualCards();
        if (monthlyLimit != null) VirtualCardLimits.validAmount(monthlyLimit);
        requireCard(cardId);
        SubscriptionPolicy.Detected detected = find(cardId, subscriptionId);
        VirtualCards.Details virtual = virtualCards.createForMerchant(cardId, detected.key(), nameOf(cardId, detected));
        if (monthlyLimit != null) {
            if (virtualLimits == null) throw new IllegalStateException("Limite de cartão virtual não configurado");
            virtualLimits.set(cardId, virtual.virtualCardId(), monthlyLimit);
        }
        return virtual;
    }

    /** Apaga o virtual exclusivo da assinatura: a próxima cobrança dela é recusada. */
    public VirtualCards.Output deleteVirtualCard(UUID cardId, UUID subscriptionId) {
        requireVirtualCards();
        requireCard(cardId);
        SubscriptionPolicy.Detected detected = find(cardId, subscriptionId);
        VirtualCards.Output virtual = virtualCards.forMerchant(cardId, detected.key())
                .orElseThrow(() -> new NotFoundException("A assinatura não tem cartão virtual exclusivo"));
        return virtualCards.delete(cardId, virtual.virtualCardId());
    }

    /**
     * Pula meses sem cancelar: o virtual exclusivo da assinatura fica bloqueado até a véspera de
     * {@code resumeOn} (as cobranças nesse tempo são recusadas, com o aviso de compra recusada) e volta
     * sozinho nesse dia ({@link #runPauseEnds}). Pausar de novo troca a data. Os dias pausados não contam
     * na detecção: a assinatura não some nem parece cancelada, e a próxima cobrança esperada pula os meses
     * pausados. Sem virtual exclusivo não dá: o Kage só consegue recusar a cobrança no número dele.
     */
    @org.springframework.transaction.annotation.Transactional
    public Item pause(UUID cardId, UUID subscriptionId, LocalDate resumeOn) {
        requireVirtualCards();
        requireCard(cardId);
        LocalDate today = DomainTime.today();
        if (resumeOn == null) throw new ValidationException("Informe quando a assinatura volta (resumeOn)");
        if (!resumeOn.isAfter(today)) throw new ValidationException("A assinatura tem de voltar depois de hoje");
        if (resumeOn.isAfter(today.plusDays(MAX_PAUSE_DAYS))) {
            throw new ValidationException("Pausa de no máximo " + MAX_PAUSE_DAYS + " dias");
        }
        SubscriptionPolicy.Detected detected = find(cardId, subscriptionId);
        virtualCards.pauseForMerchant(cardId, detected.key(), resumeOn).orElseThrow(() -> new BusinessRuleException(
                "Crie o cartão virtual exclusivo da assinatura para poder pausar"));
        return item(cardId, find(cardId, subscriptionId));
    }

    /** Acaba a pausa hoje: o virtual exclusivo volta a aceitar as cobranças. */
    @org.springframework.transaction.annotation.Transactional
    public Item resume(UUID cardId, UUID subscriptionId) {
        requireVirtualCards();
        requireCard(cardId);
        SubscriptionPolicy.Detected detected = find(cardId, subscriptionId);
        VirtualCards.Output virtual = virtualCards.forMerchant(cardId, detected.key())
                .filter(v -> v.resumesOn() != null)
                .orElseThrow(() -> new NotFoundException("A assinatura não está pausada"));
        virtualCards.endPause(virtual.virtualCardId());
        return item(cardId, find(cardId, subscriptionId));
    }

    /**
     * Rodada diária (job ou backoffice): termina as pausas que voltam até {@code today} — o virtual
     * desbloqueia e o cliente é avisado. Um dia sem rodada não perde nada (pega as atrasadas). Virtual
     * apagado ou expirado nesse meio-tempo só fecha a pausa, sem aviso. Cada pausa na própria transação.
     */
    public PauseRunOutput runPauseEnds(LocalDate today) {
        if (transactions == null) throw new IllegalStateException("Transações não configuradas");
        requireVirtualCards();
        List<com.kage.card.domain.repository.SubscriptionPauseRepository.Pause> due = virtualCards.pausesEndingBy(today);
        int resumed = 0;
        for (var pause : due) {
            try {
                Boolean done = transactions.execute(tx -> {
                    Optional<VirtualCards.Output> virtual = virtualCards.endPause(pause.virtualCardId());
                    if (virtual.isEmpty()) return false;
                    eventPublisher.publishSubscriptionResumed(pause.cardId(), idOf(pause.cardId(), pause.merchantKey()),
                            virtual.get().merchant(), pause.virtualCardId());
                    return true;
                });
                if (Boolean.TRUE.equals(done)) resumed++;
            } catch (RuntimeException e) {
                logger.warn("Fim da pausa do virtual {} fica para a próxima rodada: {}", pause.virtualCardId(), e.getMessage());
            }
        }
        if (!due.isEmpty()) logger.info("Pausas de assinatura terminadas em {}: {} ({} voltaram)", today, due.size(), resumed);
        return new PauseRunOutput(today, due.size(), resumed);
    }

    /**
     * Uma cobrança que não veio porque a assinatura estava pausada ou cancelada.
     *
     * @param reason   PAUSED ou CANCELLED
     * @param upcoming ainda não chegou o dia (pausa em andamento): é o que vai economizar
     */
    public record SavedCharge(LocalDate date, BigDecimal amount, String reason, boolean upcoming) {}

    /**
     * @param saved          o que deixou de pagar no ano (cobranças que já deviam ter vindo)
     * @param upcoming       o que ainda vai deixar de pagar no ano com a pausa em andamento
     * @param skippedCharges quantas cobranças já deixaram de vir no ano
     */
    public record SavingsItem(UUID subscriptionId, String name, String status, BigDecimal saved, BigDecimal upcoming,
                              int skippedCharges, List<SavedCharge> charges) {}

    /**
     * Quanto o cliente economizou com as assinaturas no ano, pausando e cancelando pelo virtual exclusivo
     * ({@link SubscriptionSavingsPolicy}).
     *
     * @param savedAllTime o que já economizou em todos os anos
     * @param message      a frase pronta para a tela
     */
    public record Savings(UUID cardId, int year, BigDecimal saved, BigDecimal savedByPausing,
                          BigDecimal savedByCancelling, BigDecimal upcoming, BigDecimal savedAllTime, String message,
                          List<SavingsItem> subscriptions) {}

    /**
     * Economia das assinaturas no ano ({@code year} nulo = o ano de hoje): cada cobrança que não veio porque
     * a assinatura estava pausada ou com o virtual exclusivo apagado, pelo valor da última cobrança antes
     * disso. As mais economizadas primeiro; dispensadas ("não é assinatura") ficam de fora.
     */
    public Savings savings(UUID cardId, Integer year) {
        requireCard(cardId);
        LocalDate today = DomainTime.today();
        int y = year == null ? today.getYear() : year;
        if (y < 2000 || y > today.getYear() + 1) throw new ValidationException("Ano inválido: " + y);
        Map<String, String> names = dismissals.namesOf(cardId);
        BigDecimal pausing = BigDecimal.ZERO;
        BigDecimal cancelling = BigDecimal.ZERO;
        BigDecimal upcoming = BigDecimal.ZERO;
        BigDecimal allTime = BigDecimal.ZERO;
        List<SavingsItem> items = new ArrayList<>();
        for (SkippedOf of : skippedAll(cardId, today)) {
            SubscriptionPolicy.Detected d = of.detected();
            List<SubscriptionSavingsPolicy.Skipped> skipped = of.skipped();
            BigDecimal saved = BigDecimal.ZERO;
            BigDecimal coming = BigDecimal.ZERO;
            int count = 0;
            List<SavedCharge> charges = new ArrayList<>();
            for (SubscriptionSavingsPolicy.Skipped s : skipped) {
                if (!s.upcoming()) allTime = allTime.add(s.amount());
                if (s.date().getYear() != y) continue;
                charges.add(new SavedCharge(s.date(), s.amount(), s.reason().name(), s.upcoming()));
                if (s.upcoming()) {
                    coming = coming.add(s.amount());
                } else {
                    saved = saved.add(s.amount());
                    count++;
                    if (s.reason() == SubscriptionSavingsPolicy.Reason.PAUSED) pausing = pausing.add(s.amount());
                    else cancelling = cancelling.add(s.amount());
                }
            }
            if (charges.isEmpty()) continue;
            upcoming = upcoming.add(coming);
            Item item = item(cardId, d, today, false, names.get(d.key()));
            items.add(new SavingsItem(item.id(), item.name(), item.status(), saved, coming, count, List.copyOf(charges)));
        }
        items.sort(Comparator.comparing(SavingsItem::saved, Comparator.reverseOrder())
                .thenComparing(SavingsItem::upcoming, Comparator.reverseOrder()).thenComparing(SavingsItem::name));
        BigDecimal saved = pausing.add(cancelling);
        return new Savings(cardId, y, saved, pausing, cancelling, upcoming, allTime,
                savingsMessage(y, pausing, cancelling, upcoming), List.copyOf(items));
    }

    private record SkippedOf(SubscriptionPolicy.Detected detected, List<SubscriptionSavingsPolicy.Skipped> skipped) {}

    /** As cobranças que não vieram de cada assinatura (sem as dispensadas), vendo o calendário até {@code today}. */
    private List<SkippedOf> skippedAll(UUID cardId, LocalDate today) {
        Map<String, List<SubscriptionSavingsPolicy.Block>> blocks = savingsBlocks(cardId);
        if (blocks.isEmpty()) return List.of();
        Map<UUID, UUID> paidWith = paidWith(cardId);
        List<SubscriptionPolicy.Charge> all = charges(cardId);
        Set<String> dismissed = dismissals.findByCardId(cardId);
        List<SkippedOf> result = new ArrayList<>();
        for (SubscriptionPolicy.Detected d : detectAll(cardId)) {
            if (dismissed.contains(d.key()) || !blocks.containsKey(d.key())) continue;
            List<SubscriptionPolicy.Charge> sameMerchant = all.stream()
                    .filter(c -> d.key().equals(SubscriptionPolicy.merchantKey(c.description()))).toList();
            List<SubscriptionSavingsPolicy.Skipped> skipped = SubscriptionSavingsPolicy.skipped(sameMerchant,
                    blocks.get(d.key()), paidWith, today);
            if (!skipped.isEmpty()) result.add(new SkippedOf(d, skipped));
        }
        return result;
    }

    /**
     * Uma assinatura que não cobrou nesta fatura.
     *
     * @param reason PAUSED ou CANCELLED
     */
    public record SavedOnInvoice(String name, String reason, BigDecimal amount) {}

    /**
     * Economia de uma fatura que fechou: as cobranças que não vieram no período dela.
     *
     * @param savedInYear o que já economizou no ano da fatura, até o fechamento
     */
    public record InvoiceSavings(UUID cardId, String referenceMonth, BigDecimal saved, List<SavedOnInvoice> subscriptions,
                                 int year, BigDecimal savedInYear) {}

    /**
     * Fatura fechou: quanto deixou de pagar nela pausando e cancelando assinaturas — as cobranças esperadas
     * entre o fechamento anterior (exclusive) e este (inclusive). Sem economia, não avisa. Chamar na
     * transação do fechamento (o aviso sai uma vez, com a fatura fechada).
     */
    public Optional<InvoiceSavings> savingsOnInvoice(UUID cardId, Invoice invoice) {
        LocalDate closing = invoice.getClosingDate();
        LocalDate previous = invoiceRepository.findByCardIdAndReferenceMonth(cardId, invoice.getReferenceMonth().minusMonths(1))
                .map(Invoice::getClosingDate).orElse(closing.minusMonths(1));
        Map<String, String> names = dismissals.namesOf(cardId);
        BigDecimal saved = BigDecimal.ZERO;
        BigDecimal inYear = BigDecimal.ZERO;
        List<SavedOnInvoice> items = new ArrayList<>();
        for (SkippedOf of : skippedAll(cardId, closing)) {
            BigDecimal here = BigDecimal.ZERO;
            SubscriptionSavingsPolicy.Reason reason = null;
            for (SubscriptionSavingsPolicy.Skipped s : of.skipped()) {
                if (s.upcoming()) continue;
                if (s.date().getYear() == closing.getYear()) inYear = inYear.add(s.amount());
                if (s.date().isAfter(previous) && !s.date().isAfter(closing)) {
                    here = here.add(s.amount());
                    reason = s.reason();
                }
            }
            if (reason == null) continue;
            saved = saved.add(here);
            items.add(new SavedOnInvoice(names.getOrDefault(of.detected().key(), of.detected().name()), reason.name(), here));
        }
        if (items.isEmpty()) return Optional.empty();
        items.sort(Comparator.comparing(SavedOnInvoice::amount, Comparator.reverseOrder()).thenComparing(SavedOnInvoice::name));
        InvoiceSavings result = new InvoiceSavings(cardId, invoice.getReferenceMonth().toString(), saved, List.copyOf(items),
                closing.getYear(), inYear);
        eventPublisher.publishSubscriptionSavings(result);
        return Optional.of(result);
    }

    static String savingsMessage(int year, BigDecimal pausing, BigDecimal cancelling, BigDecimal upcoming) {
        BigDecimal saved = pausing.add(cancelling);
        boolean coming = upcoming.signum() > 0;
        if (saved.signum() == 0) {
            return coming ? "Com as pausas em andamento, você vai economizar " + money(upcoming) + " em " + year + "."
                    : "Nenhuma economia com assinaturas em " + year
                    + ": pause ou cancele uma pelo cartão virtual exclusivo dela.";
        }
        String how = pausing.signum() > 0 && cancelling.signum() > 0 ? "pausando e cancelando"
                : pausing.signum() > 0 ? "pausando" : "cancelando";
        return "Você economizou " + money(saved) + " em " + year + " " + how + " assinaturas."
                + (coming ? " Com as pausas em andamento, mais " + money(upcoming) + "." : "");
    }

    private static String money(BigDecimal amount) {
        return java.text.NumberFormat.getCurrencyInstance(java.util.Locale.forLanguageTag("pt-BR"))
                .format(amount).replace(' ', ' ');
    }

    /** As pausas e os cancelamentos (virtual exclusivo apagado) de cada estabelecimento. */
    private Map<String, List<SubscriptionSavingsPolicy.Block>> savingsBlocks(UUID cardId) {
        if (virtualCards == null) return Map.of();
        Map<String, List<SubscriptionSavingsPolicy.Block>> blocks = new java.util.HashMap<>();
        for (var p : virtualCards.pausesOf(cardId)) {
            blocks.computeIfAbsent(p.merchantKey(), k -> new ArrayList<>()).add(new SubscriptionSavingsPolicy.Block(
                    SubscriptionSavingsPolicy.Reason.PAUSED, p.pausedOn(), p.end(), p.virtualCardId()));
        }
        List<VirtualCards.MerchantCard> cards = virtualCards.merchantCardsOf(cardId);
        for (VirtualCards.MerchantCard c : cards) {
            if (c.deletedOn() == null) continue;
            // cancelada até criar outro virtual exclusivo do mesmo estabelecimento
            LocalDate until = cards.stream()
                    .filter(o -> o.merchantKey().equals(c.merchantKey()) && !o.virtualCardId().equals(c.virtualCardId())
                            && !o.createdOn().isBefore(c.deletedOn()))
                    .map(VirtualCards.MerchantCard::createdOn).min(Comparator.naturalOrder()).orElse(null);
            blocks.computeIfAbsent(c.merchantKey(), k -> new ArrayList<>()).add(new SubscriptionSavingsPolicy.Block(
                    SubscriptionSavingsPolicy.Reason.CANCELLED, c.deletedOn(), until, c.virtualCardId()));
        }
        return blocks;
    }

    /** Em que virtual cada compra foi feita (as do físico não entram). */
    private Map<UUID, UUID> paidWith(UUID cardId) {
        Map<UUID, UUID> paid = new java.util.HashMap<>();
        for (Invoice invoice : invoiceRepository.findByCardId(cardId)) {
            for (InvoiceItem item : invoice.getItems()) {
                if (item.isPurchase() && item.virtualCardId() != null) paid.put(item.purchaseId(), item.virtualCardId());
            }
        }
        return paid;
    }

    private void requireVirtualCards() {
        if (virtualCards == null) throw new IllegalStateException("Cartões virtuais não configurados");
    }

    /** Desfaz o {@link #dismiss}. */
    public Item restore(UUID cardId, UUID subscriptionId) {
        requireCard(cardId);
        SubscriptionPolicy.Detected detected = find(cardId, subscriptionId);
        dismissals.restore(cardId, detected.key());
        return item(cardId, detected);
    }

    /**
     * Depois de uma compra aprovada: se ela é a cobrança mais recente de uma assinatura, avisa quando
     * a assinatura acabou de ser reconhecida (sem esta compra não era) ou quando veio com valor diferente
     * da anterior — nunca os dois: a assinatura nova nasce de duas cobranças iguais. Chamar dentro da
     * transação da compra (a compra já gravada).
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
        List<SubscriptionPolicy.Paused> paused = pausesByKey(cardId).getOrDefault(key, List.of());
        SubscriptionPolicy.Detected detected = SubscriptionPolicy.detectOne(key, sameMerchant, paused).orElse(null);
        if (detected == null || !detected.last().purchaseId().equals(purchaseId)) return;
        if (dismissals.isDismissed(cardId, key)) return;
        BigDecimal monthly = charge.cost();
        List<SubscriptionPolicy.Charge> before = sameMerchant.stream().filter(c -> !c.purchaseId().equals(purchaseId))
                .toList();
        String name = nameOf(cardId, detected);
        if (SubscriptionPolicy.detectOne(key, before, paused).isEmpty()) {
            eventPublisher.publishSubscriptionDetected(cardId, idOf(cardId, key), name, charge.currency(),
                    charge.amount(), monthly.multiply(BigDecimal.valueOf(12)), detected.nextChargeDate());
            checkCap(cardId, key, name, true, monthly);
            return;
        }
        SubscriptionPolicy.PriceChange change = detected.latestChange().orElse(null);
        if (change == null) return;
        eventPublisher.publishSubscriptionPriceChanged(cardId, idOf(cardId, key), name, change.currency(),
                change.from(), change.to(), change.percent(), monthly.multiply(BigDecimal.valueOf(12)));
        if (change.to().compareTo(change.from()) > 0) {
            BigDecimal previous = detected.charges().get(detected.charges().size() - 2).cost();
            checkCap(cardId, key, name, false, monthly.subtract(previous));
        }
    }

    /**
     * Uma assinatura nova ou um reajuste aumentou o total do mês em {@code increase} (em reais): avisa se o
     * total passou do teto. Já acima do teto, avisa de novo a cada aumento. Pausada não conta no total.
     */
    private void checkCap(UUID cardId, String key, String name, boolean newSubscription, BigDecimal increase) {
        if (increase.signum() <= 0 || dismissals.capOf(cardId).isEmpty()) return;
        UUID id = idOf(cardId, key);
        Output list = list(cardId);
        boolean counted = list.subscriptions().stream()
                .anyMatch(i -> i.id().equals(id) && !i.dismissed() && Status.ACTIVE.name().equals(i.status()));
        if (!counted || !CapStatus.EXCEEDED.name().equals(list.cap().status())) return;
        eventPublisher.publishSubscriptionCapExceeded(cardId, id, name, newSubscription, increase, list.monthlyTotal(),
                list.cap().amount(), list.cap().suggestion());
    }

    /**
     * Rodada diária (job ou backoffice): para cada cartão ativo, lembra das assinaturas cuja próxima
     * cobrança esperada cai entre hoje e daqui a {@value #REMIND_DAYS_BEFORE} dias — uma vez por cobrança,
     * então um dia sem rodada não perde o lembrete. Dispensadas e as que parecem canceladas não lembram.
     * Cada cartão na própria transação (o lembrete e o evento no outbox juntos).
     */
    public RunOutput runReminders(LocalDate today) {
        if (transactions == null) throw new IllegalStateException("Transações não configuradas");
        List<UUID> cards = cardRepository.findActiveIds();
        int sent = 0;
        for (UUID cardId : cards) {
            try {
                Integer count = transactions.execute(tx -> remind(cardId, today));
                sent += count == null ? 0 : count;
            } catch (RuntimeException e) {
                logger.warn("Lembrete de assinaturas do cartão {} fica para a próxima rodada: {}", cardId, e.getMessage());
            }
        }
        if (sent > 0) logger.info("Lembretes de assinatura de {}: {}", today, sent);
        return new RunOutput(today, cards.size(), sent);
    }

    private int remind(UUID cardId, LocalDate today) {
        Set<String> dismissed = dismissals.findByCardId(cardId);
        int sent = 0;
        for (SubscriptionPolicy.Detected d : detectAll(cardId)) {
            if (dismissed.contains(d.key()) || !d.activeOn(today)) continue;
            LocalDate next = d.nextChargeDate();
            long days = java.time.temporal.ChronoUnit.DAYS.between(today, next);
            if (days < 0 || days > REMIND_DAYS_BEFORE) continue;
            if (!dismissals.markReminded(cardId, d.key(), next, DomainTime.now())) continue;
            SubscriptionPolicy.Charge last = d.last();
            eventPublisher.publishSubscriptionUpcoming(cardId, idOf(cardId, d.key()), nameOf(cardId, d), last.currency(),
                    last.amount(), last.cost(), next, (int) days);
            sent++;
        }
        return sent;
    }

    /**
     * Fatura fechou: resumo das assinaturas dela — quantas cobraram e quanto, quais mudaram de valor e quais
     * cobraram na fatura anterior mas não nesta. Dispensadas ficam de fora; sem nada a dizer, não avisa.
     * Chamar na transação do fechamento (o evento sai uma vez, com a fatura fechada).
     */
    public Optional<Summary> afterInvoiceClosed(UUID cardId, Invoice invoice) {
        Set<UUID> here = purchasesOf(invoice);
        Set<UUID> before = invoiceRepository.findByCardIdAndReferenceMonth(cardId, invoice.getReferenceMonth().minusMonths(1))
                .map(CardSubscriptions::purchasesOf).orElse(Set.of());
        Set<String> dismissed = dismissals.findByCardId(cardId);
        Map<String, String> names = dismissals.namesOf(cardId);
        int count = 0;
        BigDecimal total = BigDecimal.ZERO;
        BigDecimal annual = BigDecimal.ZERO;
        List<SummaryChange> changes = new ArrayList<>();
        List<String> missing = new ArrayList<>();
        for (SubscriptionPolicy.Detected d : detectAll(cardId)) {
            if (dismissed.contains(d.key())) continue;
            String name = names.getOrDefault(d.key(), d.name());
            int lastHere = -1;
            BigDecimal sum = BigDecimal.ZERO;
            for (int i = 0; i < d.charges().size(); i++) {
                if (here.contains(d.charges().get(i).purchaseId())) {
                    lastHere = i;
                    sum = sum.add(d.charges().get(i).cost());
                }
            }
            if (lastHere >= 0) {
                count++;
                total = total.add(sum);
                annual = annual.add(d.charges().get(lastHere).cost().multiply(BigDecimal.valueOf(12)));
                d.changeAt(lastHere).ifPresent(c ->
                        changes.add(new SummaryChange(name, c.currency(), c.from(), c.to(), c.percent())));
            } else if (before.contains(d.last().purchaseId())
                    && !d.pausedBetween(d.last().chargedAt().toLocalDate(), DomainTime.today().plusDays(1))) {
                // pausada não "sumiu": o cliente pulou o mês
                missing.add(name);
            }
        }
        if (count == 0 && missing.isEmpty()) return Optional.empty();
        Summary summary = new Summary(cardId, invoice.getReferenceMonth().toString(), count, total, annual,
                List.copyOf(changes), List.copyOf(missing));
        eventPublisher.publishSubscriptionSummary(summary);
        return Optional.of(summary);
    }

    /** As assinaturas do cartão, descontando os dias pausados de cada uma. */
    private List<SubscriptionPolicy.Detected> detectAll(UUID cardId) {
        return SubscriptionPolicy.detect(charges(cardId), pausesByKey(cardId));
    }

    private Map<String, List<SubscriptionPolicy.Paused>> pausesByKey(UUID cardId) {
        if (virtualCards == null) return Map.of();
        return virtualCards.pausesOf(cardId).stream().collect(Collectors.groupingBy(
                com.kage.card.domain.repository.SubscriptionPauseRepository.Pause::merchantKey,
                Collectors.mapping(p -> new SubscriptionPolicy.Paused(p.pausedOn(), p.end()), Collectors.toList())));
    }

    private static Set<UUID> purchasesOf(Invoice invoice) {
        return invoice.getItems().stream().filter(InvoiceItem::isPurchase).map(InvoiceItem::purchaseId)
                .collect(Collectors.toSet());
    }

    /** Id estável: o mesmo estabelecimento no mesmo cartão é sempre a mesma assinatura. */
    static UUID idOf(UUID cardId, String key) {
        return UUID.nameUUIDFromBytes(("SUBSCRIPTION:" + cardId + ":" + key).getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    private SubscriptionPolicy.Detected find(UUID cardId, UUID subscriptionId) {
        return detectAll(cardId).stream()
                .filter(d -> idOf(cardId, d.key()).equals(subscriptionId)).findFirst()
                .orElseThrow(() -> new NotFoundException("Assinatura não encontrada"));
    }

    private Item item(UUID cardId, SubscriptionPolicy.Detected d, LocalDate today, boolean dismissed, String customName) {
        SubscriptionPolicy.Charge last = d.last();
        VirtualCards.Output virtual = virtualCards == null ? null : virtualCards.forMerchant(cardId, d.key()).orElse(null);
        LocalDate resumesOn = virtual == null ? null : virtual.resumesOn();
        boolean active = d.activeOn(today);
        Status status = resumesOn != null ? Status.PAUSED : active ? Status.ACTIVE : Status.INACTIVE;
        List<Charge> history = new ArrayList<>();
        for (SubscriptionPolicy.Charge c : d.charges()) {
            history.add(new Charge(c.purchaseId(), c.chargedAt().toLocalDate(), c.currency(), c.amount(), c.cost()));
        }
        return new Item(idOf(cardId, d.key()), customName != null ? customName : d.name(), d.name(), customName != null,
                last.currency(), last.amount(), last.cost(),
                last.cost().multiply(BigDecimal.valueOf(12)), status.name(),
                d.charges().get(0).chargedAt().toLocalDate(), last.chargedAt().toLocalDate(),
                status != Status.INACTIVE ? d.nextChargeDate() : null, d.lastPriceChange().orElse(null), dismissed,
                List.copyOf(history), virtual, resumesOn);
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
