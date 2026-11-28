package com.kage.card;

import com.kage.AbstractIntegrationTest;
import com.kage.card.application.usecase.AuthorizePurchase;
import com.kage.card.application.usecase.CardSubscriptions;
import com.kage.card.application.usecase.IssueCard;
import com.kage.card.application.usecase.RegisterPurchase;
import com.kage.card.application.usecase.VirtualCardLimits;
import com.kage.card.application.usecase.VirtualCards;
import com.kage.card.domain.repository.CardRepository;
import com.kage.notification.application.usecase.ListNotifications;
import com.kage.shared.domain.DomainTime;
import com.kage.shared.domain.exception.BusinessRuleException;
import com.kage.shared.domain.exception.NotFoundException;
import com.kage.shared.domain.exception.ValidationException;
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

/** Teto por fatura do cartão virtual, com o fluxo real da bandeira (AuthorizePurchase). Cartão de R$ 10.000, fecha dia 10. */
class VirtualCardLimitIntegrationTest extends AbstractIntegrationTest {

    @Autowired IssueCard issueCard;
    @Autowired AuthorizePurchase authorizePurchase;
    @Autowired VirtualCards virtualCards;
    @Autowired VirtualCardLimits virtualCardLimits;
    @Autowired CardSubscriptions cardSubscriptions;
    @Autowired CardRepository cardRepository;
    @Autowired ListNotifications listNotifications;

    @AfterEach
    void resetClock() {
        DomainTime.reset();
    }

    private static void today(LocalDate date) {
        ZoneId zone = ZoneId.systemDefault();
        DomainTime.use(Clock.fixed(date.atTime(10, 0).atZone(zone).toInstant(), zone));
    }

    private static LocalDate d(int month, int day) {
        return LocalDate.of(2035, month, day);
    }

    private record Setup(UUID customerId, UUID cardId) {}

    private Setup card() {
        today(d(1, 1));
        IssueCard.Input input = issueCardInput(new BigDecimal("10000.00"), 10, 20);
        return new Setup(input.customerId(), issueCard.execute(input).cardId());
    }

    private RegisterPurchase.Output buy(UUID cardId, String description, String amount, LocalDate date, String virtualNumber) {
        today(date);
        return authorizePurchase.execute(new RegisterPurchase.Input(cardId, UUID.randomUUID(), description,
                new BigDecimal(amount), date.atTime(9, 0), 1, virtualNumber));
    }

    private BigDecimal available(UUID cardId) {
        return cardRepository.findById(cardId).orElseThrow().availableLimit().amount();
    }

    private List<ListNotifications.Item> declined(UUID customerId) {
        return listNotifications.execute(new ListNotifications.Input(customerId, false)).notifications().stream()
                .filter(n -> n.type().equals("CARD_PURCHASE_DECLINED")).toList();
    }

    @Test
    void compraQuePassaDoTeto_eRecusada_eNadaMuda_aFaturaSeguinteZera() {
        Setup s = card();
        VirtualCards.Details virtual = virtualCards.create(new VirtualCards.Input(s.cardId(), "Streaming", "PERMANENT"));
        VirtualCardLimits.Output set = virtualCardLimits.set(s.cardId(), virtual.virtualCardId(), new BigDecimal("50"));
        assertThat(set.monthlyLimit()).isEqualByComparingTo("50.00");
        assertThat(set.spent()).isEqualByComparingTo("0");
        assertThat(set.remaining()).isEqualByComparingTo("50.00");
        assertThat(set.nickname()).isEqualTo("Streaming");

        buy(s.cardId(), "Streaming A", "39.90", d(1, 5), virtual.number());
        assertThat(virtualCardLimits.get(s.cardId(), virtual.virtualCardId())).satisfies(o -> {
            assertThat(o.month()).isEqualTo("2035-01");
            assertThat(o.spent()).isEqualByComparingTo("39.90");
            assertThat(o.remaining()).isEqualByComparingTo("10.10");
        });
        BigDecimal availableBefore = available(s.cardId());

        assertThatThrownBy(() -> buy(s.cardId(), "Streaming B", "15.00", d(1, 6), virtual.number()))
                .isInstanceOf(BusinessRuleException.class)
                .hasMessage("Passa do limite de R$ 50,00 por fatura do cartão virtual (já usados R$ 39,90)");
        // desfeita: nem limite consumido nem linha na fatura
        assertThat(available(s.cardId())).isEqualByComparingTo(availableBefore);
        assertThat(virtualCardLimits.get(s.cardId(), virtual.virtualCardId()).spent()).isEqualByComparingTo("39.90");
        awaitUntil(() -> !declined(s.customerId()).isEmpty(), Duration.ofSeconds(15));
        assertThat(declined(s.customerId())).singleElement().satisfies(n -> assertThat(n.message())
                .isEqualTo("A compra de R$ 15,00 em Streaming B no cartão virtual \"Streaming\" foi recusada: Passa do "
                        + "limite de R$ 50,00 por fatura do cartão virtual (já usados R$ 39,90)."));

        buy(s.cardId(), "Streaming B", "10.10", d(1, 6), virtual.number()); // exatamente o teto: passa
        buy(s.cardId(), "Mercado", "500.00", d(1, 7), null); // o físico não tem teto
        buy(s.cardId(), "Streaming B", "40.00", d(1, 12), virtual.number()); // depois do fechamento: fatura de fevereiro
        assertThat(virtualCardLimits.get(s.cardId(), virtual.virtualCardId()).spent())
                .as("a fatura atual continua a de janeiro (aberta)").isEqualByComparingTo("50.00");

        virtualCardLimits.remove(s.cardId(), virtual.virtualCardId());
        buy(s.cardId(), "Streaming C", "15.00", d(1, 8), virtual.number()); // sem teto
        assertThat(virtualCardLimits.get(s.cardId(), virtual.virtualCardId()).monthlyLimit()).isNull();
        assertThatThrownBy(() -> virtualCardLimits.remove(s.cardId(), virtual.virtualCardId()))
                .isInstanceOf(NotFoundException.class).hasMessage("O cartão virtual não tem limite");
    }

    @Test
    void validacoes() {
        Setup s = card();
        UUID virtual = virtualCards.create(new VirtualCards.Input(s.cardId(), "Loja", "PERMANENT")).virtualCardId();
        assertThatThrownBy(() -> virtualCardLimits.set(s.cardId(), virtual, BigDecimal.ZERO))
                .isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> virtualCardLimits.set(s.cardId(), virtual, new BigDecimal("10.001")))
                .isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> virtualCardLimits.set(s.cardId(), virtual, null)).isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> virtualCardLimits.get(s.cardId(), UUID.randomUUID())).isInstanceOf(NotFoundException.class);
        virtualCards.delete(s.cardId(), virtual);
        assertThatThrownBy(() -> virtualCardLimits.set(s.cardId(), virtual, BigDecimal.TEN))
                .isInstanceOf(BusinessRuleException.class).hasMessage("Cartão virtual já foi apagado");
    }

    @Test
    void virtualDaAssinaturaComTeto_reajusteAcimaERecusado() {
        Setup s = card();
        buy(s.cardId(), "Netflix", "39.90", d(1, 15), null);
        buy(s.cardId(), "Netflix", "39.90", d(2, 15), null);
        UUID netflix = cardSubscriptions.list(s.cardId()).subscriptions().get(0).id();

        // teto inválido: nada é criado
        assertThatThrownBy(() -> cardSubscriptions.createVirtualCard(s.cardId(), netflix, BigDecimal.ZERO))
                .isInstanceOf(ValidationException.class);
        assertThat(virtualCards.list(s.cardId())).isEmpty();

        VirtualCards.Details virtual = cardSubscriptions.createVirtualCard(s.cardId(), netflix, new BigDecimal("45"));
        assertThat(virtualCardLimits.get(s.cardId(), virtual.virtualCardId()).monthlyLimit()).isEqualByComparingTo("45.00");
        buy(s.cardId(), "Netflix", "39.90", d(3, 15), virtual.number());
        assertThatThrownBy(() -> buy(s.cardId(), "Netflix", "49.90", d(4, 15), virtual.number()))
                .isInstanceOf(BusinessRuleException.class)
                .hasMessage("Passa do limite de R$ 45,00 por fatura do cartão virtual (já usados R$ 0,00)");
    }
}
