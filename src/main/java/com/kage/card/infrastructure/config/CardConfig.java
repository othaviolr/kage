package com.kage.card.infrastructure.config;

import com.kage.account.domain.repository.AccountEntryRepository;
import com.kage.account.domain.repository.AccountRepository;
import com.kage.account.infrastructure.CardAccountValidationServiceImpl;
import com.kage.account.infrastructure.CardBillingAccountServiceImpl;
import com.kage.card.domain.service.CardBillingAccountService;
import com.kage.card.application.usecase.*;
import com.kage.card.domain.repository.CardPlasticRepository;
import com.kage.card.domain.repository.LimitAlertRepository;
import com.kage.card.domain.service.ExchangeRateProvider;
import com.kage.card.infrastructure.fx.BcbPtaxExchangeRateProvider;
import com.kage.card.infrastructure.fx.FixedExchangeRateProvider;
import com.kage.card.domain.repository.LimitOfferRepository;
import com.kage.card.domain.repository.CardRepository;
import com.kage.card.domain.repository.DisputeRepository;
import com.kage.card.domain.repository.PurchaseCategoryRepository;
import com.kage.card.infrastructure.persistence.JdbcPurchaseCategoryRepository;
import com.kage.card.application.usecase.PurchaseCategories;
import com.kage.boleto.domain.service.BillingBoletoGateway;
import com.kage.card.infrastructure.boleto.InvoiceBillingBoletoGateway;
import com.kage.card.infrastructure.pix.InvoicePixBillingGateway;
import com.kage.payment.domain.service.PixBillingGateway;
import com.kage.card.application.usecase.CategoryBudgets;
import com.kage.card.application.usecase.CardSubscriptions;
import com.kage.card.application.usecase.VirtualCardLimits;
import com.kage.card.infrastructure.persistence.JdbcCategoryBudgetRepository;
import com.kage.card.domain.repository.InvoiceRepository;
import com.kage.card.domain.repository.VirtualCardRepository;
import com.kage.card.domain.service.CardNumberService;
import com.kage.card.infrastructure.security.HmacCardNumberService;
import org.springframework.beans.factory.annotation.Value;
import com.kage.card.domain.service.CardAccountValidationService;
import com.kage.card.domain.service.CardCustomerValidationService;
import com.kage.card.infrastructure.persistence.*;
import com.kage.customer.domain.repository.CustomerRepository;
import com.kage.customer.infrastructure.CardHolderDirectoryImpl;
import com.kage.customer.infrastructure.CustomerValidationServiceImpl;
import com.kage.card.domain.service.CardHolderDirectory;
import com.kage.card.infrastructure.export.PdfInvoiceRenderer;
import com.kage.card.infrastructure.messaging.CardEvents;
import com.kage.card.infrastructure.messaging.OutboxCardEventPublisher;
import com.kage.card.infrastructure.scheduling.BillingScheduler;
import com.kage.shared.infrastructure.messaging.OutboxEventPublisher;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import com.kage.card.domain.repository.CashbackAccountCreditRepository;
import com.kage.card.infrastructure.persistence.JdbcCashbackAccountCreditRepository;

import java.time.Clock;

@Configuration
public class CardConfig {

    @Bean
    public CardRepository cardRepository(CardJpaRepository cardJpaRepository) {
        return new CardRepositoryImpl(cardJpaRepository);
    }

    @Bean
    public InvoiceRepository invoiceRepository(InvoiceJpaRepository invoiceJpaRepository,
                                               InvoiceItemJpaRepository invoiceItemJpaRepository) {
        return new InvoiceRepositoryImpl(invoiceJpaRepository, invoiceItemJpaRepository);
    }

    @Bean
    public CardCustomerValidationService cardCustomerValidationService(CustomerRepository customerRepository) {
        return new CustomerValidationServiceImpl(customerRepository);
    }

    @Bean
    public CardAccountValidationService cardAccountValidationService(AccountRepository accountRepository) {
        return new CardAccountValidationServiceImpl(accountRepository);
    }

    @Bean
    public IssueCard issueCard(CardRepository cardRepository,
                               CardCustomerValidationService cardCustomerValidationService,
                               CardAccountValidationService cardAccountValidationService,
                               CardPlastics cardPlastics) {
        return new IssueCard(cardRepository, cardCustomerValidationService, cardAccountValidationService, cardPlastics);
    }

    @Bean
    public LimitOfferRepository limitOfferRepository(JdbcTemplate jdbcTemplate) {
        return new JdbcLimitOfferRepository(jdbcTemplate);
    }

    @Bean
    public CreditLimits creditLimits(CardRepository cardRepository, InvoiceRepository invoiceRepository,
                                     LimitOfferRepository limitOfferRepository, CardEventPublisher cardEventPublisher,
                                     org.springframework.transaction.PlatformTransactionManager transactionManager) {
        return new CreditLimits(cardRepository, invoiceRepository, limitOfferRepository, cardEventPublisher,
                new org.springframework.transaction.support.TransactionTemplate(transactionManager));
    }

    /** Análise de limite de todos os cartões ativos: todo dia 1º. Os testes desligam. */
    @Bean
    @ConditionalOnProperty(name = "kage.card-limits.scheduler-enabled", havingValue = "true", matchIfMissing = true)
    public CreditLimitReviewScheduler creditLimitReviewScheduler(CreditLimits creditLimits, Clock clock) {
        return new CreditLimitReviewScheduler(creditLimits, clock);
    }

    public static class CreditLimitReviewScheduler {
        private final CreditLimits creditLimits;
        private final Clock clock;

        CreditLimitReviewScheduler(CreditLimits creditLimits, Clock clock) {
            this.creditLimits = creditLimits;
            this.clock = clock;
        }

        @org.springframework.scheduling.annotation.Scheduled(cron = "${kage.card-limits.cron:0 0 9 1 * *}",
                zone = "${kage.card-limits.zone:America/Sao_Paulo}")
        public void run() {
            creditLimits.runReviews(java.time.LocalDate.now(clock));
        }
    }

    @Bean
    public CardHolderDirectory cardHolderDirectory(CustomerRepository customerRepository) {
        return new CardHolderDirectoryImpl(customerRepository);
    }

    @Bean
    public InvoiceDocuments invoiceDocuments(CardRepository cardRepository, InvoiceRepository invoiceRepository,
                                             CardPlasticRepository cardPlasticRepository,
                                             VirtualCardRepository virtualCardRepository,
                                             CardHolderDirectory cardHolderDirectory) {
        return new InvoiceDocuments(cardRepository, invoiceRepository, cardPlasticRepository, virtualCardRepository,
                cardHolderDirectory, new PdfInvoiceRenderer());
    }

    @Bean
    public CardTransactions cardTransactions(CardRepository cardRepository, InvoiceRepository invoiceRepository,
                                             VirtualCardRepository virtualCardRepository,
                                             CardPlasticRepository cardPlasticRepository,
                                             PurchaseCategoryRepository purchaseCategoryRepository,
                                             DisputeRepository disputeRepository) {
        return new CardTransactions(cardRepository, invoiceRepository, virtualCardRepository, cardPlasticRepository,
                purchaseCategoryRepository, disputeRepository);
    }

    @Bean
    public CategoryBudgets categoryBudgets(CardRepository cardRepository, InvoiceRepository invoiceRepository,
                                           JdbcTemplate jdbcTemplate, PurchaseCategoryRepository purchaseCategoryRepository,
                                           PurchaseCategories purchaseCategories, CardEventPublisher cardEventPublisher) {
        return new CategoryBudgets(cardRepository, invoiceRepository, new JdbcCategoryBudgetRepository(jdbcTemplate),
                purchaseCategoryRepository, purchaseCategories, cardEventPublisher);
    }

    @Bean
    public PurchaseCategoryRepository purchaseCategoryRepository(JdbcTemplate jdbcTemplate) {
        return new JdbcPurchaseCategoryRepository(jdbcTemplate);
    }

    @Bean
    public PurchaseCategories purchaseCategories(CardRepository cardRepository, InvoiceRepository invoiceRepository,
                                                 PurchaseCategoryRepository purchaseCategoryRepository,
                                                 DisputeRepository disputeRepository) {
        return new PurchaseCategories(cardRepository, invoiceRepository, purchaseCategoryRepository, disputeRepository);
    }

    @Bean
    public CardPlasticRepository cardPlasticRepository(JdbcTemplate jdbcTemplate) {
        return new JdbcCardPlasticRepository(jdbcTemplate);
    }

    @Bean
    public CardPlastics cardPlastics(CardRepository cardRepository, CardPlasticRepository cardPlasticRepository,
                                     CardNumberService cardNumberService, CardEventPublisher cardEventPublisher) {
        return new CardPlastics(cardRepository, cardPlasticRepository, cardNumberService, cardEventPublisher);
    }

    @Bean
    public GetCard getCard(CardRepository cardRepository) {
        return new GetCard(cardRepository);
    }

    @Bean
    public BlockCard blockCard(CardRepository cardRepository) {
        return new BlockCard(cardRepository);
    }

    @Bean
    public UnblockCard unblockCard(CardRepository cardRepository) {
        return new UnblockCard(cardRepository);
    }

    @Bean
    public RegisterPurchase registerPurchase(CardRepository cardRepository, InvoiceRepository invoiceRepository,
                                             VirtualCards virtualCards, CardPlastics cardPlastics,
                                             CardEventPublisher cardEventPublisher, LimitUsageAlerts limitUsageAlerts,
                                             CardPurchaseControls cardPurchaseControls,
                                             ExchangeRateProvider exchangeRateProvider, JdbcTemplate jdbcTemplate,
                                             PurchaseCategoryRepository purchaseCategoryRepository,
                                             CategoryBudgets categoryBudgets, CardSubscriptions cardSubscriptions,
                                             VirtualCardLimits virtualCardLimits) {
        return new RegisterPurchase(cardRepository, invoiceRepository, virtualCards, cardPlastics, cardEventPublisher,
                limitUsageAlerts, cardPurchaseControls, exchangeRateProvider,
                new JdbcInternationalPurchaseRepository(jdbcTemplate), purchaseCategoryRepository, categoryBudgets,
                cardSubscriptions, virtualCardLimits);
    }

    @Bean
    public VirtualCardLimits virtualCardLimits(CardRepository cardRepository, InvoiceRepository invoiceRepository,
                                               VirtualCardRepository virtualCardRepository, JdbcTemplate jdbcTemplate) {
        return new VirtualCardLimits(cardRepository, invoiceRepository, virtualCardRepository,
                new JdbcVirtualCardLimitRepository(jdbcTemplate));
    }

    @Bean
    public CardSubscriptions cardSubscriptions(CardRepository cardRepository, InvoiceRepository invoiceRepository,
                                               JdbcTemplate jdbcTemplate, DisputeRepository disputeRepository,
                                               CardEventPublisher cardEventPublisher,
                                               org.springframework.transaction.PlatformTransactionManager transactionManager,
                                               VirtualCards virtualCards, VirtualCardLimits virtualCardLimits) {
        return new CardSubscriptions(cardRepository, invoiceRepository, new JdbcInternationalPurchaseRepository(jdbcTemplate),
                disputeRepository, new JdbcSubscriptionDismissalRepository(jdbcTemplate), cardEventPublisher,
                new org.springframework.transaction.support.TransactionTemplate(transactionManager), virtualCards,
                virtualCardLimits);
    }

    @Bean
    @ConditionalOnProperty(name = "kage.subscriptions.scheduler-enabled", havingValue = "true", matchIfMissing = true)
    public SubscriptionReminderScheduler subscriptionReminderScheduler(CardSubscriptions cardSubscriptions, Clock clock) {
        return new SubscriptionReminderScheduler(cardSubscriptions, clock);
    }

    /**
     * Lembrete das assinaturas: uma vez por dia, de manhã (padrão: 10:00 de Brasília). Antes, termina as
     * pausas do dia — a assinatura que voltou hoje pode ter o lembrete da cobrança que vem aí.
     */
    public static class SubscriptionReminderScheduler {
        private final CardSubscriptions cardSubscriptions;
        private final Clock clock;

        SubscriptionReminderScheduler(CardSubscriptions cardSubscriptions, Clock clock) {
            this.cardSubscriptions = cardSubscriptions;
            this.clock = clock;
        }

        @org.springframework.scheduling.annotation.Scheduled(cron = "${kage.subscriptions.cron:0 0 10 * * *}",
                zone = "${kage.subscriptions.zone:America/Sao_Paulo}")
        public void run() {
            java.time.LocalDate today = java.time.LocalDate.now(clock);
            cardSubscriptions.runPauseEnds(today);
            cardSubscriptions.runReminders(today);
        }
    }

    /**
     * kage.fx.source: "bcb" = PTAX de venda do Banco Central (API Olinda, só o passado); "fixed" (padrão)
     * = kage.fx.fixed-rates — determinístico, e permite compras com datas futuras na coleção do Postman.
     */
    @Bean
    public ExchangeRateProvider exchangeRateProvider(@Value("${kage.fx.source:fixed}") String source,
                                                     @Value("${kage.fx.fixed-rates:USD=5.50,EUR=6.00,GBP=7.00}") String fixedRates,
                                                     @Value("${kage.fx.bcb-url:https://olinda.bcb.gov.br}") String bcbUrl) {
        if ("bcb".equalsIgnoreCase(source)) {
            org.springframework.http.client.SimpleClientHttpRequestFactory factory =
                    new org.springframework.http.client.SimpleClientHttpRequestFactory();
            factory.setConnectTimeout(java.time.Duration.ofSeconds(5));
            factory.setReadTimeout(java.time.Duration.ofSeconds(10));
            return new BcbPtaxExchangeRateProvider(org.springframework.web.client.RestClient.builder()
                    .baseUrl(bcbUrl).requestFactory(factory).build());
        }
        if (!"fixed".equalsIgnoreCase(source)) {
            throw new IllegalStateException("kage.fx.source deve ser 'bcb' ou 'fixed', não '" + source + "'");
        }
        return new FixedExchangeRateProvider(fixedRates);
    }

    @Bean
    public CardPurchaseControls cardPurchaseControls(CardRepository cardRepository, JdbcTemplate jdbcTemplate) {
        return new CardPurchaseControls(cardRepository, new JdbcPurchaseControlsRepository(jdbcTemplate));
    }

    @Bean
    public BillingBoletoGateway billingBoletoGateway(InvoiceCharges invoiceCharges) {
        return new InvoiceBillingBoletoGateway(invoiceCharges);
    }

    @Bean
    public PixBillingGateway pixBillingGateway(InvoiceCharges invoiceCharges) {
        return new InvoicePixBillingGateway(invoiceCharges);
    }

    /**
     * @param pixKey chave PIX do Kage que recebe os pagamentos de fatura (aleatória, como as de empresa)
     */
    @Bean
    public InvoiceCharges invoiceCharges(CardRepository cardRepository, InvoiceRepository invoiceRepository,
                                         JdbcTemplate jdbcTemplate, PayInvoice payInvoice,
                                         @Value("${kage.boleto.bank-code:999}") String bankCode,
                                         @Value("${kage.cards.billing-pix-key:5b1e0c6a-2f4d-4c8e-9a7b-3d2f1e0c9b8a}") String pixKey) {
        return new InvoiceCharges(cardRepository, invoiceRepository, new JdbcInvoiceChargeRepository(jdbcTemplate),
                payInvoice, bankCode, pixKey);
    }

    @Bean
    public DueDays dueDays(CardRepository cardRepository, InvoiceRepository invoiceRepository, JdbcTemplate jdbcTemplate,
                           CardEventPublisher cardEventPublisher) {
        return new DueDays(cardRepository, invoiceRepository, new JdbcDueDayChangeRepository(jdbcTemplate),
                cardEventPublisher);
    }

    @Bean
    public LimitAlertRepository limitAlertRepository(JdbcTemplate jdbcTemplate) {
        return new JdbcLimitAlertRepository(jdbcTemplate);
    }

    @Bean
    public LimitUsageAlerts limitUsageAlerts(LimitAlertRepository limitAlertRepository,
                                             CardEventPublisher cardEventPublisher) {
        return new LimitUsageAlerts(limitAlertRepository, cardEventPublisher);
    }

    @Bean
    public AuthorizePurchase authorizePurchase(RegisterPurchase registerPurchase, VirtualCards virtualCards,
                                               CardEventPublisher cardEventPublisher) {
        return new AuthorizePurchase(registerPurchase, virtualCards, cardEventPublisher);
    }

    @Bean
    public CardNumberService cardNumberService(@Value("${kage.cards.secret}") String secret,
                                               @Value("${kage.cards.bin:529999}") String bin) {
        return new HmacCardNumberService(secret, bin);
    }

    @Bean
    public VirtualCardRepository virtualCardRepository(JdbcTemplate jdbcTemplate) {
        return new JdbcVirtualCardRepository(jdbcTemplate);
    }

    @Bean
    public VirtualCards virtualCards(CardRepository cardRepository, VirtualCardRepository virtualCardRepository,
                                     CardNumberService cardNumberService, JdbcTemplate jdbcTemplate) {
        return new VirtualCards(cardRepository, virtualCardRepository, cardNumberService,
                new JdbcVirtualCardMerchantRepository(jdbcTemplate),
                new com.kage.card.infrastructure.persistence.JdbcSubscriptionPauseRepository(jdbcTemplate));
    }

    @Bean
    public GetInvoice getInvoice(CardRepository cardRepository, InvoiceRepository invoiceRepository) {
        return new GetInvoice(cardRepository, invoiceRepository);
    }

    @Bean
    public ListInvoices listInvoices(CardRepository cardRepository, InvoiceRepository invoiceRepository) {
        return new ListInvoices(cardRepository, invoiceRepository);
    }

    @Bean
    public CloseInvoice closeInvoice(CardRepository cardRepository, InvoiceRepository invoiceRepository,
                                     CardEventPublisher cardEventPublisher, FinanceInvoice financeInvoice,
                                     CardSubscriptions cardSubscriptions) {
        return new CloseInvoice(cardRepository, invoiceRepository, cardEventPublisher, financeInvoice, cardSubscriptions);
    }

    @Bean
    public FinanceInvoice financeInvoice(CardRepository cardRepository, InvoiceRepository invoiceRepository,
                                         CardEventPublisher cardEventPublisher) {
        return new FinanceInvoice(cardRepository, invoiceRepository, cardEventPublisher);
    }

    @Bean
    public AnticipateInstallments anticipateInstallments(CardRepository cardRepository, InvoiceRepository invoiceRepository) {
        return new AnticipateInstallments(cardRepository, invoiceRepository);
    }

    @Bean
    public DisputeRepository disputeRepository(JdbcTemplate jdbcTemplate) {
        return new JdbcDisputeRepository(jdbcTemplate);
    }

    @Bean
    public DisputePurchase disputePurchase(CardRepository cardRepository, InvoiceRepository invoiceRepository,
                                           DisputeRepository disputeRepository, CardEventPublisher cardEventPublisher,
                                           VirtualCards virtualCards, Cashbacks cashbacks, JdbcTemplate jdbcTemplate) {
        return new DisputePurchase(cardRepository, invoiceRepository, disputeRepository, cardEventPublisher, virtualCards,
                cashbacks, new JdbcInternationalPurchaseRepository(jdbcTemplate));
    }

    @Bean
    public CardEventPublisher cardEventPublisher(OutboxEventPublisher outboxEventPublisher) {
        return new OutboxCardEventPublisher(outboxEventPublisher);
    }

    @Bean
    public TopicExchange cardExchange() {
        return new TopicExchange(CardEvents.EXCHANGE);
    }

    @Bean
    public CardBillingAccountService cardBillingAccountService(AccountRepository accountRepository,
                                                               AccountEntryRepository accountEntryRepository) {
        return new CardBillingAccountServiceImpl(accountRepository, accountEntryRepository);
    }

    @Bean
    public CashbackAccountCreditRepository cashbackAccountCreditRepository(JdbcTemplate jdbcTemplate) {
        return new JdbcCashbackAccountCreditRepository(jdbcTemplate);
    }

    @Bean
    public Cashbacks cashbacks(CardRepository cardRepository, InvoiceRepository invoiceRepository,
                               DisputeRepository disputeRepository, CardEventPublisher cardEventPublisher,
                               CashbackAccountCreditRepository cashbackAccountCreditRepository,
                               CardBillingAccountService cardBillingAccountService) {
        return new Cashbacks(cardRepository, invoiceRepository, disputeRepository, cardEventPublisher,
                cashbackAccountCreditRepository, cardBillingAccountService);
    }

    @Bean
    public PayInvoice payInvoice(CardRepository cardRepository, InvoiceRepository invoiceRepository,
                                 CardBillingAccountService cardBillingAccountService,
                                 CardEventPublisher cardEventPublisher, Cashbacks cashbacks) {
        return new PayInvoice(cardRepository, invoiceRepository, cardBillingAccountService, cardEventPublisher, cashbacks);
    }

    @Bean
    public SetAutoDebit setAutoDebit(CardRepository cardRepository) {
        return new SetAutoDebit(cardRepository);
    }

    @Bean
    public RunBillingCycle runBillingCycle(InvoiceRepository invoiceRepository, CardRepository cardRepository,
                                           CloseInvoice closeInvoice, PayInvoice payInvoice,
                                           CardEventPublisher cardEventPublisher) {
        return new RunBillingCycle(invoiceRepository, cardRepository, closeInvoice, payInvoice, cardEventPublisher);
    }

    @Bean
    @ConditionalOnProperty(name = "kage.billing.scheduler-enabled", havingValue = "true", matchIfMissing = true)
    public BillingScheduler billingScheduler(RunBillingCycle runBillingCycle, Clock clock) {
        return new BillingScheduler(runBillingCycle, clock);
    }

    @Bean
    public CancelCard cancelCard(CardRepository cardRepository, VirtualCards virtualCards, CardPlastics cardPlastics) {
        return new CancelCard(cardRepository, virtualCards, cardPlastics);
    }
}
