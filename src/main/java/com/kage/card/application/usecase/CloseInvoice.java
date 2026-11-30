package com.kage.card.application.usecase;

import com.kage.shared.domain.DomainTime;
import com.kage.card.domain.entity.Card;
import com.kage.card.domain.entity.Invoice;
import com.kage.card.domain.enums.InvoiceItemKind;
import com.kage.card.domain.enums.InvoiceStatus;
import com.kage.card.domain.repository.CardRepository;
import com.kage.card.domain.repository.InvoiceRepository;
import com.kage.card.domain.service.InstallmentPolicy;
import com.kage.card.domain.service.IofPolicy;
import com.kage.card.domain.service.RevolvingCreditPolicy;
import com.kage.shared.domain.exception.NotFoundException;
import com.kage.shared.domain.valueobject.Money;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

/**
 * Fecha a fatura de um mês (OPEN -> CLOSED): a partir daí ela não aceita novos lançamentos e passa a
 * poder ser paga. Disparado pelo ciclo de cobrança no dia de corte (ou manualmente pelo backoffice).
 *
 * Antes de fechar, faz a virada do rotativo: o saldo não pago de faturas anteriores entra nesta como
 * "Saldo anterior", com os encargos da RevolvingCreditPolicy (cortados pelo teto legal no Card), e a
 * anterior vira ROLLED_OVER. Se o saldo não pago já tinha vindo do rotativo, a regra do Bacen não deixa
 * girar de novo: ele é parcelado automaticamente (FINANCED). Tudo na mesma transação do fechamento.
 */
public class CloseInvoice {

    private static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("MM/yyyy");

    public record Input(UUID cardId, String referenceMonth) {}
    public record Output(UUID invoiceId, UUID cardId, String referenceMonth, String status,
                         BigDecimal total, LocalDate closingDate, LocalDate dueDate) {}

    private final CardRepository cardRepository;
    private final InvoiceRepository invoiceRepository;
    private final CardEventPublisher eventPublisher;
    private final FinanceInvoice financeInvoice;
    private final CardSubscriptions subscriptions;

    public CloseInvoice(CardRepository cardRepository, InvoiceRepository invoiceRepository,
                        CardEventPublisher eventPublisher, FinanceInvoice financeInvoice) {
        this(cardRepository, invoiceRepository, eventPublisher, financeInvoice, null);
    }

    /** @param subscriptions o resumo das assinaturas da fatura que fechou */
    public CloseInvoice(CardRepository cardRepository, InvoiceRepository invoiceRepository,
                        CardEventPublisher eventPublisher, FinanceInvoice financeInvoice,
                        CardSubscriptions subscriptions) {
        this.subscriptions = subscriptions;
        this.cardRepository = cardRepository;
        this.invoiceRepository = invoiceRepository;
        this.eventPublisher = eventPublisher;
        this.financeInvoice = financeInvoice;
    }

    @Transactional
    public Output execute(Input input) {
        YearMonth referenceMonth = ReferenceMonths.parse(input.referenceMonth());

        Card card = cardRepository.findById(input.cardId())
                .orElseThrow(() -> new NotFoundException("Cartão não encontrado"));

        Invoice invoice = invoiceRepository.findByCardIdAndReferenceMonth(input.cardId(), referenceMonth)
                .orElseThrow(() -> new NotFoundException("Fatura não encontrada para o mês " + referenceMonth));

        boolean rolled = false;
        if (invoice.getStatus() == InvoiceStatus.OPEN) {
            for (Invoice previous : invoiceRepository.findByCardId(card.getId())) {
                if (previous.getStatus() == InvoiceStatus.CLOSED && previous.getReferenceMonth().isBefore(referenceMonth)
                        && !previous.remaining().isZero()) {
                    if (previous.hasPreviousBalance()) {
                        // regra do Bacen: o rotativo só vale por um ciclo. Este saldo já veio do rotativo,
                        // então não gira de novo — vira parcelamento automático, a juros menores
                        financeInvoice.finance(card, previous, InstallmentPolicy.AUTO_INSTALLMENTS, referenceMonth, invoice);
                        invoiceRepository.save(previous);
                    } else {
                        rollInto(previous, invoice, card);
                    }
                    rolled = true;
                }
            }
        }

        boolean credited = settleCredits(invoice, card);

        invoice.close();
        if (credited && invoice.remaining().isZero()) {
            invoice.pay(); // os créditos cobriram tudo: quitada sem pagamento
            if (invoice.hasPreviousBalance()) card.settleRevolving();
        }
        Invoice saved = invoiceRepository.save(invoice);
        if (rolled || credited) cardRepository.save(card);
        eventPublisher.publishInvoiceClosed(saved);
        if (subscriptions != null) {
            subscriptions.afterInvoiceClosed(card.getId(), saved);
            subscriptions.savingsOnInvoice(card.getId(), saved);
        }

        return new Output(saved.getId(), saved.getCardId(), saved.getReferenceMonth().toString(),
                saved.getStatus().name(), saved.total().amount(), saved.getClosingDate(), saved.getDueDate());
    }

    private void rollInto(Invoice previous, Invoice target, Card card) {
        LocalDateTime now = DomainTime.now();
        Money paid = previous.getPaidAmount();
        Money minimum = previous.minimumPayment();
        Money carried = previous.rollOver(now);
        String month = previous.getReferenceMonth().format(MONTH);

        target.addCharge(InvoiceItemKind.PREVIOUS_BALANCE, previous.getId(), "Saldo anterior da fatura de " + month, carried, now);

        RevolvingCreditPolicy.Charges proposed = RevolvingCreditPolicy.chargesFor(carried, paid, minimum,
                previous.getDueDate(), target.getClosingDate());
        Money allowed = card.applyRevolvingCharges(carried, proposed.total());

        // teto legal: o que couber, na ordem juros -> multa -> mora
        Money room = allowed;
        Money interest = take(proposed.revolvingInterest(), room);
        room = room.subtract(interest);
        Money fine = take(proposed.lateFine(), room);
        room = room.subtract(fine);
        Money lateInterest = take(proposed.lateInterest(), room);

        target.addCharge(InvoiceItemKind.REVOLVING_INTEREST, previous.getId(), "Juros do rotativo (fatura de " + month + ")", interest, now);
        target.addCharge(InvoiceItemKind.LATE_FINE, previous.getId(), "Multa por atraso (fatura de " + month + ")", fine, now);
        target.addCharge(InvoiceItemKind.LATE_INTEREST, previous.getId(), "Juros de mora (fatura de " + month + ")", lateInterest, now);

        // IOF sobre o saldo financiado, do vencimento da fatura anterior ao da nova (fora do teto legal)
        Money iof = IofPolicy.revolving(carried, ChronoUnit.DAYS.between(previous.getDueDate(), target.getDueDate()));
        target.addCharge(InvoiceItemKind.IOF, previous.getId(), "IOF do rotativo (fatura de " + month + ")", iof, now);
        card.addTax(iof);

        invoiceRepository.save(previous);
        eventPublisher.publishInvoiceRolledOver(previous, target, carried, interest.add(fine).add(lateInterest), proposed.late());
    }

    /**
     * Créditos (contestação, saldo credor): o que abateu cobranças desta fatura reduz a dívida e devolve
     * limite; o que passou do total vai para a fatura seguinte como saldo credor.
     *
     * @return se havia algum crédito
     */
    private boolean settleCredits(Invoice invoice, Card card) {
        if (invoice.credits().isZero()) return false;
        card.absorbCredit(invoice.absorbedCredits());

        Money leftover = invoice.creditBalance();
        if (!leftover.isZero()) {
            YearMonth month = invoice.getReferenceMonth().plusMonths(1);
            Invoice next = invoiceRepository.findByCardIdAndReferenceMonth(card.getId(), month)
                    .orElseGet(() -> Invoice.open(card.getId(), month, card.getClosingDay(), card.getDueDay()));
            next.addCredit(InvoiceItemKind.CREDIT_BALANCE, invoice.getId(),
                    "Saldo credor da fatura de " + invoice.getReferenceMonth().format(MONTH), leftover, DomainTime.now());
            invoiceRepository.save(next);
        }
        return true;
    }

    private static Money take(Money wanted, Money available) {
        return wanted.isGreaterThan(available) ? available : wanted;
    }
}
