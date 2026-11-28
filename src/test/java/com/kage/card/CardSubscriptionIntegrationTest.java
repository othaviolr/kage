package com.kage.card;

import com.kage.AbstractIntegrationTest;
import com.kage.card.application.usecase.CardSubscriptions;
import com.kage.card.application.usecase.IssueCard;
import com.kage.card.application.usecase.RegisterPurchase;
import com.kage.notification.application.usecase.ListNotifications;
import com.kage.shared.domain.DomainTime;
import com.kage.shared.domain.exception.NotFoundException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Assinaturas com o fluxo real (compra → outbox → RabbitMQ → caixa de entrada). Cartão de R$ 10.000
 * que fecha dia 10 e vence dia 20; 2035. Câmbio fixo: USD a 5,50 + 4% = R$ 5,72; IOF 3,5%.
 */
class CardSubscriptionIntegrationTest extends AbstractIntegrationTest {

    private static final String TYPE = "CARD_SUBSCRIPTION_PRICE_CHANGED";

    @Autowired IssueCard issueCard;
    @Autowired RegisterPurchase registerPurchase;
    @Autowired CardSubscriptions cardSubscriptions;
    @Autowired ListNotifications listNotifications;

    @AfterEach
    void resetClock() {
        DomainTime.reset();
    }

    private static void today(LocalDate date) {
        ZoneId zone = ZoneId.systemDefault();
        DomainTime.use(Clock.fixed(date.atTime(10, 0).atZone(zone).toInstant(), zone));
    }

    private record Setup(UUID customerId, UUID cardId) {}

    private Setup card() {
        today(LocalDate.of(2035, 1, 1));
        IssueCard.Input input = issueCardInput(new BigDecimal("10000.00"), 10, 20);
        return new Setup(input.customerId(), issueCard.execute(input).cardId());
    }

    private void buy(UUID cardId, String description, String amount, LocalDate date, int installments, String currency) {
        today(date);
        registerPurchase.execute(new RegisterPurchase.Input(cardId, UUID.randomUUID(), description, new BigDecimal(amount),
                date.atTime(9, 0), installments, null, null, null, currency, null));
    }

    private void buy(UUID cardId, String description, String amount, LocalDate date) {
        buy(cardId, description, amount, date, 1, null);
    }

    private static LocalDate d(int month, int day) {
        return LocalDate.of(2035, month, day);
    }

    private List<ListNotifications.Item> alerts(UUID customerId) {
        return listNotifications.execute(new ListNotifications.Input(customerId, false)).notifications().stream()
                .filter(n -> n.type().equals(TYPE)).toList();
    }

    private void await(UUID customerId, int count) {
        awaitUntil(() -> alerts(customerId).size() >= count, Duration.ofSeconds(15));
    }

    private CardSubscriptions.Item named(UUID cardId, String name) {
        return cardSubscriptions.list(cardId).subscriptions().stream().filter(s -> s.name().equals(name)).findFirst()
                .orElseThrow();
    }

    @Test
    void mesmoValorTodoMes_viraAssinatura_eOReajusteAvisa() {
        Setup s = card();
        buy(s.cardId(), "Netflix", "39.90", d(1, 15));
        buy(s.cardId(), "Mercado Bom Preço", "412.30", d(1, 16));
        buy(s.cardId(), "Netflix", "39.90", d(2, 15));
        buy(s.cardId(), "Mercado Bom Preço", "388.15", d(2, 16)); // todo mês, mas nunca o mesmo valor
        buy(s.cardId(), "Netflix", "39.90", d(3, 15));
        buy(s.cardId(), "Netflix", "1200.00", d(3, 20), 3, null); // parcelada: não é a assinatura

        CardSubscriptions.Output before = cardSubscriptions.list(s.cardId());
        assertThat(before.subscriptions()).singleElement().satisfies(sub -> {
            assertThat(sub.name()).isEqualTo("Netflix");
            assertThat(sub.currency()).isEqualTo("BRL");
            assertThat(sub.amount()).isEqualByComparingTo("39.90");
            assertThat(sub.annualCost()).isEqualByComparingTo("478.80");
            assertThat(sub.status()).isEqualTo("ACTIVE");
            assertThat(sub.firstChargeDate()).isEqualTo(d(1, 15));
            assertThat(sub.nextChargeDate()).isEqualTo(d(4, 15));
            assertThat(sub.lastPriceChange()).isNull();
            assertThat(sub.charges()).hasSize(3);
        });
        assertThat(before.monthlyTotal()).isEqualByComparingTo("39.90");
        // as cobranças de mesmo valor não avisam nada
        sleep(Duration.ofMillis(500));
        assertThat(alerts(s.customerId())).isEmpty();

        buy(s.cardId(), "Netflix", "44.90", d(4, 15));
        await(s.customerId(), 1);
        assertThat(alerts(s.customerId())).singleElement().satisfies(n -> {
            assertThat(n.title()).isEqualTo("Assinatura mais cara: Netflix");
            assertThat(n.message()).isEqualTo("A cobrança de Netflix subiu de R$ 39,90 para R$ 44,90 (+12,5%). "
                    + "No ano, são R$ 538,80. Se você não esperava o reajuste, confira com o estabelecimento ou "
                    + "conteste a compra.");
        });
        CardSubscriptions.Item netflix = named(s.cardId(), "Netflix");
        assertThat(netflix.annualCost()).isEqualByComparingTo("538.80");
        assertThat(netflix.lastPriceChange()).satisfies(c -> {
            assertThat(c.from()).isEqualByComparingTo("39.90");
            assertThat(c.percent()).isEqualByComparingTo("12.5");
            assertThat(c.at()).isEqualTo(d(4, 15));
        });

        // mesmo valor novo no mês seguinte: sem aviso
        buy(s.cardId(), "Netflix", "44.90", d(5, 15));
        sleep(Duration.ofMillis(500));
        assertThat(alerts(s.customerId())).hasSize(1);
        assertThat(cardSubscriptions.get(s.cardId(), netflix.id()).charges()).hasSize(5);

        // dois meses sem cobrança: parece cancelada, sai dos totais
        today(d(7, 1));
        CardSubscriptions.Output later = cardSubscriptions.list(s.cardId());
        assertThat(later.subscriptions()).singleElement().satisfies(sub -> {
            assertThat(sub.status()).isEqualTo("INACTIVE");
            assertThat(sub.nextChargeDate()).isNull();
        });
        assertThat(later.activeCount()).isZero();
        assertThat(later.annualTotal()).isEqualByComparingTo("0");
    }

    @Test
    void emDolar_comparaNaMoeda_eOCustoTemOIof() {
        Setup s = card();
        buy(s.cardId(), "Streamly", "10.00", d(1, 3), 1, "USD");
        buy(s.cardId(), "Streamly", "10.00", d(2, 3), 1, "USD");
        CardSubscriptions.Item streamly = named(s.cardId(), "Streamly");
        assertThat(streamly.currency()).isEqualTo("USD");
        assertThat(streamly.amount()).isEqualByComparingTo("10.00");
        assertThat(streamly.monthlyCost()).isEqualByComparingTo("59.20"); // 57,20 + IOF 2,00
        assertThat(streamly.annualCost()).isEqualByComparingTo("710.40");

        buy(s.cardId(), "Streamly", "8.00", d(3, 3), 1, "USD");
        await(s.customerId(), 1);
        assertThat(alerts(s.customerId())).singleElement().satisfies(n -> {
            assertThat(n.title()).isEqualTo("Assinatura mais barata: Streamly");
            assertThat(n.message()).isEqualTo("A cobrança de Streamly baixou de USD 10,00 para USD 8,00 (-20%). "
                    + "No ano, são R$ 568,32.");
        });
    }

    @Test
    void naoEAssinatura_someDosTotais_eParaDeAvisar_eDaParaDesfazer() {
        Setup s = card();
        buy(s.cardId(), "Clube do Vinho", "149.00", d(1, 5));
        buy(s.cardId(), "Clube do Vinho", "149.00", d(2, 5));
        buy(s.cardId(), "Academia", "99.90", d(1, 8));
        buy(s.cardId(), "Academia", "99.90", d(2, 8));
        UUID clube = named(s.cardId(), "Clube do Vinho").id();
        assertThat(cardSubscriptions.list(s.cardId()).annualTotal()).isEqualByComparingTo("2986.80"); // (149 + 99,90) × 12

        CardSubscriptions.Item dismissed = cardSubscriptions.dismiss(s.cardId(), clube);
        assertThat(dismissed.dismissed()).isTrue();
        cardSubscriptions.dismiss(s.cardId(), clube); // de novo: sem erro
        CardSubscriptions.Output list = cardSubscriptions.list(s.cardId());
        assertThat(list.subscriptions()).extracting(CardSubscriptions.Item::name).containsExactly("Academia", "Clube do Vinho");
        assertThat(list.activeCount()).isEqualTo(1);
        assertThat(list.annualTotal()).isEqualByComparingTo("1198.80");

        buy(s.cardId(), "Clube do Vinho", "169.00", d(3, 5)); // dispensada: sem aviso
        sleep(Duration.ofMillis(500));
        assertThat(alerts(s.customerId())).isEmpty();

        assertThat(cardSubscriptions.restore(s.cardId(), clube).dismissed()).isFalse();
        buy(s.cardId(), "Clube do Vinho", "179.00", d(4, 5));
        await(s.customerId(), 1);
        assertThat(alerts(s.customerId())).singleElement().satisfies(n ->
                assertThat(n.message()).startsWith("A cobrança de Clube do Vinho subiu de R$ 169,00 para R$ 179,00 (+5,9%)."));

        assertThatThrownBy(() -> cardSubscriptions.get(s.cardId(), UUID.randomUUID())).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> cardSubscriptions.list(UUID.randomUUID())).isInstanceOf(NotFoundException.class);
    }
}
