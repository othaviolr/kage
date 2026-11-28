package com.kage.card.application.usecase;

import com.kage.card.domain.entity.Invoice;
import com.kage.card.domain.entity.VirtualCard;
import com.kage.card.domain.repository.CardRepository;
import com.kage.card.domain.repository.InvoiceRepository;
import com.kage.card.domain.repository.VirtualCardLimitRepository;
import com.kage.card.domain.repository.VirtualCardRepository;
import com.kage.card.domain.valueobject.InvoiceItem;
import com.kage.shared.domain.DomainTime;
import com.kage.shared.domain.exception.BusinessRuleException;
import com.kage.shared.domain.exception.NotFoundException;
import com.kage.shared.domain.exception.ValidationException;
import com.kage.shared.domain.valueobject.Money;

import java.math.BigDecimal;
import java.text.NumberFormat;
import java.time.YearMonth;
import java.util.Locale;
import java.util.UUID;

/**
 * Teto por fatura de um cartão virtual (opcional): R$ 50 na Netflix, por exemplo. As compras feitas com
 * o virtual numa fatura — cada parcela na fatura dela, como no resumo por categoria — não passam do teto;
 * a que passaria é recusada ({@link #checkPurchase}), com o aviso de compra recusada. Protege de um
 * reajuste abusivo ou de um número vazado. O limite do cartão continua valendo por cima.
 */
public class VirtualCardLimits {

    static final BigDecimal MAX_AMOUNT = new BigDecimal("1000000.00");

    /**
     * @param monthlyLimit nulo = sem teto
     * @param month        a fatura atual ("yyyy-MM"); {@code spent} é o que o virtual já gastou nela
     * @param remaining    quanto ainda cabe; nulo sem teto
     */
    public record Output(UUID virtualCardId, String nickname, BigDecimal monthlyLimit, String month, BigDecimal spent,
                         BigDecimal remaining) {}

    private final CardRepository cardRepository;
    private final InvoiceRepository invoiceRepository;
    private final VirtualCardRepository virtualCardRepository;
    private final VirtualCardLimitRepository limits;

    public VirtualCardLimits(CardRepository cardRepository, InvoiceRepository invoiceRepository,
                             VirtualCardRepository virtualCardRepository, VirtualCardLimitRepository limits) {
        this.cardRepository = cardRepository;
        this.invoiceRepository = invoiceRepository;
        this.virtualCardRepository = virtualCardRepository;
        this.limits = limits;
    }

    public Output get(UUID cardId, UUID virtualCardId) {
        VirtualCard virtual = find(cardId, virtualCardId);
        YearMonth month = CardTransactions.currentMonth(invoiceRepository.findByCardId(cardId));
        BigDecimal spent = invoiceRepository.findByCardIdAndReferenceMonth(cardId, month)
                .map(i -> spentIn(i, virtual.id(), null)).orElse(BigDecimal.ZERO);
        BigDecimal limit = limits.find(virtual.id()).map(Money::amount).orElse(null);
        return new Output(virtual.id(), virtual.nickname(), limit, month.toString(), spent,
                limit == null ? null : limit.subtract(spent));
    }

    /** Cria ou troca o teto; vale já para a fatura atual. */
    public Output set(UUID cardId, UUID virtualCardId, BigDecimal amount) {
        VirtualCard virtual = find(cardId, virtualCardId);
        if (virtual.isDeleted()) throw new BusinessRuleException("Cartão virtual já foi apagado");
        limits.save(virtual.id(), cardId, Money.of(validAmount(amount)), DomainTime.now());
        return get(cardId, virtualCardId);
    }

    public void remove(UUID cardId, UUID virtualCardId) {
        find(cardId, virtualCardId);
        if (!limits.delete(virtualCardId)) throw new NotFoundException("O cartão virtual não tem limite");
    }

    /** O teto informado é válido (para conferir antes de criar o virtual). */
    public static BigDecimal validAmount(BigDecimal amount) {
        if (amount == null || amount.signum() <= 0) throw new ValidationException("Limite do cartão virtual deve ser maior que zero");
        if (amount.stripTrailingZeros().scale() > 2) throw new ValidationException("Limite com no máximo 2 casas decimais");
        if (amount.compareTo(MAX_AMOUNT) > 0) throw new ValidationException("Limite de até R$ 1.000.000,00");
        return amount;
    }

    /**
     * Na transação da compra, com a parcela já na fatura {@code invoice} (a da compra ou da 1ª parcela):
     * se o virtual tem teto e a fatura passou dele, recusa — a exceção desfaz a compra.
     */
    public void checkPurchase(UUID virtualCardId, UUID purchaseId, Invoice invoice) {
        Money limit = limits.find(virtualCardId).orElse(null);
        if (limit == null) return;
        BigDecimal spent = spentIn(invoice, virtualCardId, null);
        if (spent.compareTo(limit.amount()) <= 0) return;
        BigDecimal before = spentIn(invoice, virtualCardId, purchaseId);
        throw new BusinessRuleException("Passa do limite de " + money(limit.amount()) + " por fatura do cartão virtual "
                + "(já usados " + money(before) + ")");
    }

    /** Compras do virtual na fatura; sem a {@code except} (nula = todas). */
    private static BigDecimal spentIn(Invoice invoice, UUID virtualCardId, UUID except) {
        return invoice.getItems().stream()
                .filter(InvoiceItem::isPurchase)
                .filter(i -> virtualCardId.equals(i.virtualCardId()))
                .filter(i -> except == null || !except.equals(i.purchaseId()))
                .map(i -> i.amount().amount())
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private VirtualCard find(UUID cardId, UUID virtualCardId) {
        cardRepository.findById(cardId).orElseThrow(() -> new NotFoundException("Cartão não encontrado"));
        return virtualCardRepository.findById(virtualCardId).filter(v -> v.cardId().equals(cardId))
                .orElseThrow(() -> new NotFoundException("Cartão virtual não encontrado"));
    }

    private static String money(BigDecimal amount) {
        return NumberFormat.getCurrencyInstance(Locale.forLanguageTag("pt-BR")).format(amount).replace(' ', ' ');
    }
}
