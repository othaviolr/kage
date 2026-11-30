package com.kage.payment.infrastructure;

import com.kage.account.domain.repository.AccountRepository;
import com.kage.account.infrastructure.AccountHolderDirectoryImpl;
import com.kage.account.infrastructure.AccountValidationServiceImpl;
import com.kage.account.infrastructure.PixAccountDebitImpl;
import com.kage.payment.domain.repository.PixBillingPaymentRepository;
import com.kage.payment.domain.service.PixAccountDebit;
import com.kage.payment.domain.service.PixBillingGateway;
import com.kage.customer.domain.repository.CustomerRepository;
import com.kage.payment.domain.repository.PixAutomaticRepository;
import com.kage.payment.domain.service.AccountHolderDirectory;
import com.kage.payment.application.usecase.*;
import com.kage.payment.domain.repository.PixKeyRepository;
import com.kage.payment.domain.repository.PixRecurrenceRepository;
import com.kage.payment.domain.repository.PixRefundRepository;
import com.kage.payment.domain.repository.PixTransactionRepository;
import com.kage.payment.domain.service.AccountValidationService;
import com.kage.payment.infrastructure.messaging.OutboxPixEventPublisher;
import com.kage.payment.infrastructure.messaging.PixEventConsumer;
import com.kage.payment.infrastructure.persistence.*;
import com.kage.payment.infrastructure.persistence.idempotency.ProcessedEventRepository;
import com.kage.shared.infrastructure.messaging.OutboxEventPublisher;
import com.kage.payment.infrastructure.scheduling.ScheduledPixScheduler;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Clock;

@Configuration
public class PaymentConfig {

    @Bean
    public PixKeyRepository pixKeyRepository(PixKeyJpaRepository jpaRepository) {
        return new PixKeyRepositoryImpl(jpaRepository);
    }

    @Bean
    public PixTransactionRepository pixTransactionRepository(PixTransactionJpaRepository jpaRepository,
                                                             PixBillingPaymentRepository pixBillingPaymentRepository) {
        return new PixTransactionRepositoryImpl(jpaRepository, pixBillingPaymentRepository);
    }

    @Bean
    public PixBillingPaymentRepository pixBillingPaymentRepository(JdbcTemplate jdbcTemplate) {
        return new JdbcPixBillingPaymentRepository(jdbcTemplate);
    }

    @Bean
    public PixAccountDebit pixAccountDebit(AccountRepository accountRepository,
                                           com.kage.account.domain.repository.AccountEntryRepository entryRepository) {
        return new PixAccountDebitImpl(accountRepository, entryRepository);
    }

    @Bean
    public PixCopyPaste pixCopyPaste(PixKeyRepository pixKeyRepository, AccountHolderDirectory accountHolderDirectory,
                                     SendPix sendPix, PixBillingGateway pixBillingGateway,
                                     PixBillingPaymentRepository pixBillingPaymentRepository,
                                     AccountValidationService accountValidationService, PixAccountDebit pixAccountDebit,
                                     PixTransactionRepository pixTransactionRepository, Clock clock,
                                     PixCharges pixCharges) {
        return new PixCopyPaste(pixKeyRepository, accountHolderDirectory, sendPix, pixBillingGateway,
                pixBillingPaymentRepository, accountValidationService, pixAccountDebit, pixTransactionRepository, clock,
                pixCharges);
    }

    @Bean
    public PixCharges pixCharges(JdbcTemplate jdbcTemplate, PixKeyRepository pixKeyRepository,
                                 PixTransactionRepository pixTransactionRepository,
                                 AccountHolderDirectory accountHolderDirectory, PixEventPublisher pixEventPublisher) {
        return new PixCharges(new JdbcPixChargeRepository(jdbcTemplate), pixKeyRepository, pixTransactionRepository,
                accountHolderDirectory, pixEventPublisher);
    }

    @Bean
    public PixRefundRepository pixRefundRepository(PixRefundJpaRepository jpaRepository) {
        return new PixRefundRepositoryImpl(jpaRepository);
    }

    @Bean
    public AccountValidationService accountValidationService(AccountRepository accountRepository,
                                                             com.kage.account.application.usecase.LimitChanges limitChanges,
                                                             Clock clock) {
        return new AccountValidationServiceImpl(accountRepository, limitChanges, clock);
    }

    @Bean
    public RegisterPixKey registerPixKey(PixKeyRepository pixKeyRepository) {
        return new RegisterPixKey(pixKeyRepository);
    }

    @Bean
    public DeletePixKey deletePixKey(PixKeyRepository pixKeyRepository) {
        return new DeletePixKey(pixKeyRepository);
    }

    @Bean
    public GetPixKey getPixKey(PixKeyRepository pixKeyRepository) {
        return new GetPixKey(pixKeyRepository);
    }

    @Bean
    public PixEventPublisher pixEventPublisher(OutboxEventPublisher outboxEventPublisher) {
        return new OutboxPixEventPublisher(outboxEventPublisher);
    }

    @Bean
    public SendPix sendPix(PixKeyRepository pixKeyRepository,
                           PixTransactionRepository pixTransactionRepository,
                           AccountValidationService accountValidationService,
                           PixEventPublisher pixEventPublisher,
                           Clock clock) {
        return new SendPix(pixKeyRepository, pixTransactionRepository, accountValidationService, pixEventPublisher, clock);
    }

    @Bean
    public SchedulePix schedulePix(PixKeyRepository pixKeyRepository, PixTransactionRepository pixTransactionRepository,
                                   Clock clock) {
        return new SchedulePix(pixKeyRepository, pixTransactionRepository, clock);
    }

    @Bean
    public ManageScheduledPix manageScheduledPix(PixTransactionRepository pixTransactionRepository,
                                                 PixRecurrenceChain pixRecurrenceChain) {
        return new ManageScheduledPix(pixTransactionRepository, pixRecurrenceChain);
    }

    @Bean
    public PixRecurrenceRepository pixRecurrenceRepository(JdbcTemplate jdbcTemplate) {
        return new JdbcPixRecurrenceRepository(jdbcTemplate);
    }

    @Bean
    public PixRecurrenceChain pixRecurrenceChain(PixRecurrenceRepository pixRecurrenceRepository,
                                                 PixTransactionRepository pixTransactionRepository, Clock clock) {
        return new PixRecurrenceChain(pixRecurrenceRepository, pixTransactionRepository, clock);
    }

    @Bean
    public RecurringPix recurringPix(PixKeyRepository pixKeyRepository, PixRecurrenceRepository pixRecurrenceRepository,
                                     PixTransactionRepository pixTransactionRepository,
                                     PixRecurrenceChain pixRecurrenceChain, Clock clock) {
        return new RecurringPix(pixKeyRepository, pixRecurrenceRepository, pixTransactionRepository, pixRecurrenceChain,
                clock);
    }

    @Bean
    public PixAutomaticRepository pixAutomaticRepository(JdbcTemplate jdbcTemplate) {
        return new JdbcPixAutomaticRepository(jdbcTemplate);
    }

    @Bean
    public AccountHolderDirectory accountHolderDirectory(AccountRepository accountRepository,
                                                         CustomerRepository customerRepository) {
        return new AccountHolderDirectoryImpl(accountRepository, customerRepository);
    }

    @Bean
    public PixAutomatic pixAutomatic(PixAutomaticRepository pixAutomaticRepository, PixKeyRepository pixKeyRepository,
                                     PixTransactionRepository pixTransactionRepository,
                                     AccountHolderDirectory accountHolderDirectory, PixEventPublisher pixEventPublisher,
                                     Clock clock) {
        return new PixAutomatic(pixAutomaticRepository, pixKeyRepository, pixTransactionRepository, accountHolderDirectory,
                pixEventPublisher, clock);
    }

    @Bean
    public ScheduledPixExecutor scheduledPixExecutor(PixKeyRepository pixKeyRepository,
                                                     PixTransactionRepository pixTransactionRepository,
                                                     AccountValidationService accountValidationService,
                                                     PixEventPublisher pixEventPublisher,
                                                     PixRecurrenceChain pixRecurrenceChain, Clock clock) {
        return new ScheduledPixExecutor(pixKeyRepository, pixTransactionRepository, accountValidationService,
                pixEventPublisher, pixRecurrenceChain, clock);
    }

    @Bean
    public RunScheduledPix runScheduledPix(PixTransactionRepository pixTransactionRepository,
                                           ScheduledPixExecutor scheduledPixExecutor) {
        return new RunScheduledPix(pixTransactionRepository, scheduledPixExecutor);
    }

    @Bean
    @ConditionalOnProperty(name = "kage.pix.scheduler-enabled", havingValue = "true", matchIfMissing = true)
    public ScheduledPixScheduler scheduledPixScheduler(RunScheduledPix runScheduledPix, Clock clock) {
        return new ScheduledPixScheduler(runScheduledPix, clock);
    }

    @Bean
    public PixReceipts pixReceipts(PixTransactionRepository pixTransactionRepository, PixRefundRepository pixRefundRepository,
                                   AccountHolderDirectory accountHolderDirectory) {
        return new PixReceipts(pixTransactionRepository, pixRefundRepository, accountHolderDirectory);
    }

    @Bean
    public GetPixTransaction getPixTransaction(PixTransactionRepository pixTransactionRepository) {
        return new GetPixTransaction(pixTransactionRepository);
    }

    @Bean
    public RequestPixRefund requestPixRefund(PixTransactionRepository pixTransactionRepository,
                                             PixRefundRepository pixRefundRepository) {
        return new RequestPixRefund(pixTransactionRepository, pixRefundRepository);
    }

    @Bean
    public ApprovePixRefund approvePixRefund(PixRefundRepository pixRefundRepository,
                                             PixTransactionRepository pixTransactionRepository,
                                             PixEventPublisher pixEventPublisher) {
        return new ApprovePixRefund(pixRefundRepository, pixTransactionRepository, pixEventPublisher);
    }

    @Bean
    public GetPixRefund getPixRefund(PixRefundRepository pixRefundRepository) {
        return new GetPixRefund(pixRefundRepository);
    }

    @Bean
    public RejectPixRefund rejectPixRefund(PixRefundRepository pixRefundRepository) {
        return new RejectPixRefund(pixRefundRepository);
    }

    @Bean
    public PixEventConsumer pixEventConsumer(PixTransactionRepository pixTransactionRepository,
                                             PixRefundRepository pixRefundRepository,
                                             ProcessedEventRepository paymentProcessedEventRepository,
                                             PixCharges pixCharges, PixSplits pixSplits) {
        return new PixEventConsumer(pixTransactionRepository, pixRefundRepository, paymentProcessedEventRepository,
                pixCharges, pixSplits);
    }

    @Bean
    public PixSplits pixSplits(JdbcTemplate jdbcTemplate, PixCharges pixCharges, PixEventPublisher pixEventPublisher,
                               org.springframework.transaction.PlatformTransactionManager transactionManager,
                               com.kage.payment.domain.repository.PixKeyRepository pixKeyRepository,
                               com.kage.payment.domain.service.AccountHolderDirectory accountHolderDirectory) {
        return new PixSplits(new JdbcPixSplitRepository(jdbcTemplate), pixCharges, pixEventPublisher,
                new org.springframework.transaction.support.TransactionTemplate(transactionManager), pixKeyRepository,
                accountHolderDirectory);
    }

    @Bean
    public com.kage.payment.application.usecase.PixRecurringSplits pixRecurringSplits(
            JdbcTemplate jdbcTemplate, PixSplits pixSplits, PixEventPublisher pixEventPublisher,
            org.springframework.transaction.PlatformTransactionManager transactionManager) {
        return new com.kage.payment.application.usecase.PixRecurringSplits(
                new com.kage.payment.infrastructure.persistence.JdbcPixRecurringSplitRepository(jdbcTemplate), pixSplits,
                pixEventPublisher, new org.springframework.transaction.support.TransactionTemplate(transactionManager));
    }

    /**
     * Contas divididas, todo dia às 09:00 (desligado junto com os PIX agendados): primeiro gera as divisões
     * recorrentes do dia, depois avisa das que vencem.
     */
    @Bean
    @ConditionalOnProperty(name = "kage.pix.scheduler-enabled", havingValue = "true", matchIfMissing = true)
    public PixSplitReminderScheduler pixSplitReminderScheduler(PixSplits pixSplits,
                                                               com.kage.payment.application.usecase.PixRecurringSplits recurring,
                                                               Clock clock) {
        return new PixSplitReminderScheduler(pixSplits, recurring, clock);
    }

    public static class PixSplitReminderScheduler {
        private final PixSplits pixSplits;
        private final com.kage.payment.application.usecase.PixRecurringSplits recurring;
        private final Clock clock;

        PixSplitReminderScheduler(PixSplits pixSplits, com.kage.payment.application.usecase.PixRecurringSplits recurring,
                                  Clock clock) {
            this.pixSplits = pixSplits;
            this.recurring = recurring;
            this.clock = clock;
        }

        @org.springframework.scheduling.annotation.Scheduled(cron = "${kage.pix.splits-cron:0 0 9 * * *}",
                zone = "${kage.pix.zone:America/Sao_Paulo}")
        public void run() {
            java.time.LocalDate today = java.time.LocalDate.now(clock);
            recurring.runDue(today);
            pixSplits.runExpiryReminders(today);
        }
    }

    @Bean
    public ProcessedEventRepository paymentProcessedEventRepository(JdbcTemplate jdbcTemplate) {
        return new ProcessedEventRepository(jdbcTemplate);
    }
}