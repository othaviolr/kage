package com.kage.payment.infrastructure.messaging;

import com.kage.shared.domain.DomainTime;
import com.kage.payment.application.usecase.PixEventPublisher;
import com.kage.payment.application.usecase.SendPix;
import com.kage.payment.domain.entity.PixAutomaticAuthorization;
import com.kage.payment.domain.entity.PixAutomaticCharge;
import com.kage.payment.domain.entity.PixRefund;
import com.kage.payment.domain.entity.PixTransaction;
import com.kage.shared.infrastructure.messaging.OutboxEventPublisher;

public class OutboxPixEventPublisher implements PixEventPublisher {

    private final OutboxEventPublisher outbox;

    public OutboxPixEventPublisher(OutboxEventPublisher outbox) {
        this.outbox = outbox;
    }

    @Override
    public void publishPixSent(SendPix.Output output) {
        PixSentEvent event = new PixSentEvent(output.transactionId(), output.sourceAccountId(),
                output.targetPixKey(), output.targetAccountId(), output.amount(), output.status(), output.e2eId(), output.createdAt());

        outbox.publish("pix.exchange", "pix.sent", event);
    }

    @Override
    public void publishRefundApproved(PixRefund refund, PixTransaction originalTransaction) {
        PixRefundApprovedEvent event = new PixRefundApprovedEvent(refund.getRefundId(),
                originalTransaction.getTransactionId(), originalTransaction.getTargetAccountId(),
                originalTransaction.getSourceAccountId(), refund.getRefundAmount().amount());

        outbox.publish("pix.exchange", "pix.refund.approved", event);
    }

    @Override
    public void publishChargePaid(com.kage.payment.application.usecase.PixCharges.ChargePaid p) {
        outbox.publish("pix.exchange", "pix.charge.paid", new ChargePaidEvent(p.chargeId(), p.receiverAccountId(),
                p.transactionId(), p.payerName(), p.amount(), p.message(), p.singleUse(), DomainTime.instant()));
    }

    @Override
    public void publishSplitCompleted(com.kage.payment.application.usecase.PixSplits.SplitCompleted c) {
        outbox.publish("pix.exchange", "pix.split.completed", new SplitCompletedEvent(c.splitId(), c.accountId(),
                c.description(), c.received(), c.participantCount(), DomainTime.instant()));
    }

    @Override
    public void publishSplitExpiring(com.kage.payment.application.usecase.PixSplits.SplitExpiring e) {
        outbox.publish("pix.exchange", "pix.split.expiring", new SplitExpiringEvent(e.splitId(), e.accountId(),
                e.description(), e.expiresAt(), e.daysLeft(), e.missing(), e.pending(), DomainTime.instant()));
    }

    @Override
    public void publishSplitPartDeclined(com.kage.payment.application.usecase.PixSplits.PartDeclined d) {
        outbox.publish("pix.exchange", "pix.split.declined", new SplitPartDeclinedEvent(d.splitId(), d.position(),
                d.accountId(), d.name(), d.description(), d.amount(), d.reason(), d.pending(), DomainTime.instant()));
    }

    @Override
    public void publishRecurringSplitCreated(com.kage.payment.application.usecase.PixRecurringSplits.MonthCreated c) {
        outbox.publish("pix.exchange", "pix.split.recurring.created", new RecurringSplitCreatedEvent(c.recurringId(),
                c.splitId(), c.accountId(), c.description(), c.names(), c.pending(), c.kageContacts(), DomainTime.instant()));
    }

    @Override
    public void publishRecurringSplitFailed(com.kage.payment.application.usecase.PixRecurringSplits.MonthFailed f) {
        outbox.publish("pix.exchange", "pix.split.recurring.failed", new RecurringSplitFailedEvent(f.recurringId(),
                f.accountId(), f.description(), f.period(), f.reason(), f.nextRunOn(), DomainTime.instant()));
    }

    @Override
    public void publishSplitPartRequested(com.kage.payment.application.usecase.PixSplits.PartRequested r) {
        outbox.publish("pix.exchange", r.reminder() ? "pix.split.reminded" : "pix.split.requested",
                new SplitPartRequestedEvent(r.splitId(), r.position(), r.debtorAccountId(), r.organizerName(), r.description(),
                        r.amount(), r.expiresAt(), DomainTime.instant()));
    }

    @Override
    public void publishScheduledPixFailed(PixTransaction transaction, String reason) {
        outbox.publish("pix.exchange", "pix.scheduled.failed", new ScheduledPixFailedEvent(transaction.getTransactionId(),
                transaction.getSourceAccountId(), transaction.getAmount().amount(),
                transaction.getScheduledDate().toLocalDate(), reason, DomainTime.instant()));
    }

    @Override
    public void publishPixAutomaticRequested(PixAutomaticAuthorization a) {
        outbox.publish("pix.exchange", "pix.automatic.requested", new PixAutomaticRequestedEvent(a.getId(),
                a.getPayerAccountId(), a.getReceiverName(), a.getDescription(), a.getFrequency().name(),
                a.getFixedAmount() == null ? null : a.getFixedAmount().amount(), a.getStartDate(), DomainTime.instant()));
    }

    @Override
    public void publishPixAutomaticChargeScheduled(PixAutomaticAuthorization a, PixAutomaticCharge c, int attempt,
                                                   java.time.LocalDate scheduledDate) {
        outbox.publish("pix.exchange", "pix.automatic.charge.scheduled", new PixAutomaticChargeScheduledEvent(c.id(),
                a.getId(), a.getPayerAccountId(), a.getReceiverName(), a.getDescription(), c.amount().amount(), scheduledDate,
                attempt, DomainTime.instant()));
    }

    public record PixAutomaticRequestedEvent(java.util.UUID authorizationId, java.util.UUID payerAccountId,
                                             String receiverName, String description, String frequency,
                                             java.math.BigDecimal fixedAmount, java.time.LocalDate startDate,
                                             java.time.Instant occurredAt) {}

    public record PixAutomaticChargeScheduledEvent(java.util.UUID chargeId, java.util.UUID authorizationId,
                                                   java.util.UUID payerAccountId, String receiverName, String description,
                                                   java.math.BigDecimal amount, java.time.LocalDate dueDate,
                                                   int attempt, java.time.Instant occurredAt) {}

    public record ChargePaidEvent(java.util.UUID chargeId, java.util.UUID receiverAccountId,
                                  java.util.UUID transactionId, String payerName, java.math.BigDecimal amount,
                                  String message, boolean singleUse, java.time.Instant occurredAt) {}

    public record SplitPartRequestedEvent(java.util.UUID splitId, int position, java.util.UUID debtorAccountId,
                                          String organizerName, String description, java.math.BigDecimal amount,
                                          java.time.LocalDateTime expiresAt, java.time.Instant occurredAt) {}

    public record SplitPartDeclinedEvent(java.util.UUID splitId, int position, java.util.UUID accountId, String name,
                                         String description, java.math.BigDecimal amount, String reason,
                                         java.math.BigDecimal pending, java.time.Instant occurredAt) {}

    public record RecurringSplitCreatedEvent(java.util.UUID recurringId, java.util.UUID splitId, java.util.UUID accountId,
                                             String description, java.util.List<String> names,
                                             java.math.BigDecimal pending, int kageContacts, java.time.Instant occurredAt) {}

    public record RecurringSplitFailedEvent(java.util.UUID recurringId, java.util.UUID accountId, String description,
                                            String period, String reason, java.time.LocalDate nextRunOn,
                                            java.time.Instant occurredAt) {}

    public record SplitCompletedEvent(java.util.UUID splitId, java.util.UUID accountId, String description,
                                      java.math.BigDecimal received, int participantCount, java.time.Instant occurredAt) {}

    public record SplitExpiringEvent(java.util.UUID splitId, java.util.UUID accountId, String description,
                                     java.time.LocalDateTime expiresAt, int daysLeft, java.util.List<String> missing,
                                     java.math.BigDecimal pending, java.time.Instant occurredAt) {}

    public record ScheduledPixFailedEvent(java.util.UUID transactionId, java.util.UUID sourceAccountId,
                                          java.math.BigDecimal amount, java.time.LocalDate scheduledDate,
                                          String reason, java.time.Instant occurredAt) {}
}
