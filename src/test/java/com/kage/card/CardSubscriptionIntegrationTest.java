package com.kage.card;

import com.kage.AbstractIntegrationTest;
import com.kage.card.application.usecase.AuthorizePurchase;
import com.kage.card.application.usecase.CardSubscriptions;
import com.kage.card.application.usecase.CloseInvoice;
import com.kage.card.application.usecase.VirtualCards;
import com.kage.card.application.usecase.IssueCard;
import com.kage.card.application.usecase.RegisterPurchase;
import com.kage.notification.application.usecase.ListNotifications;
import com.kage.shared.domain.DomainTime;
import com.kage.shared.domain.exception.BusinessRuleException;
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
    @Autowired AuthorizePurchase authorizePurchase;
    @Autowired VirtualCards virtualCards;
    @Autowired CloseInvoice closeInvoice;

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
        return notifications(customerId, TYPE);
    }

    private List<ListNotifications.Item> notifications(UUID customerId, String type) {
        return listNotifications.execute(new ListNotifications.Input(customerId, false)).notifications().stream()
                .filter(n -> n.type().equals(type)).toList();
    }

    private void await(UUID customerId, String type, int count) {
        awaitUntil(() -> notifications(customerId, type).size() >= count, Duration.ofSeconds(15));
    }

    private RegisterPurchase.Output buyWithVirtual(UUID cardId, String description, String amount, LocalDate date,
                                                   String virtualNumber) {
        today(date);
        return authorizePurchase.execute(new RegisterPurchase.Input(cardId, UUID.randomUUID(), description,
                new BigDecimal(amount), date.atTime(9, 0), 1, virtualNumber));
    }

    @Test
    void cartaoVirtualExclusivo_soCompraDaAssinatura_eApagarCancelaDeVez() {
        Setup s = card();
        buy(s.cardId(), "Netflix", "39.90", d(1, 15));
        buy(s.cardId(), "Netflix", "39.90", d(2, 15));
        UUID netflix = named(s.cardId(), "Netflix").id();
        assertThat(named(s.cardId(), "Netflix").virtualCard()).isNull();

        VirtualCards.Details virtual = cardSubscriptions.createVirtualCard(s.cardId(), netflix);
        assertThat(virtual.number()).matches("\\d{16}");
        assertThat(virtual.cvv()).matches("\\d{3}");
        assertThat(virtual.kind()).isEqualTo("PERMANENT");
        assertThat(virtual.nickname()).isEqualTo("Netflix");
        assertThat(virtual.merchant()).isEqualTo("Netflix");
        assertThatThrownBy(() -> cardSubscriptions.createVirtualCard(s.cardId(), netflix))
                .isInstanceOf(BusinessRuleException.class).hasMessage("Já existe um cartão virtual exclusivo de Netflix");
        assertThat(named(s.cardId(), "Netflix").virtualCard()).satisfies(v -> {
            assertThat(v.virtualCardId()).isEqualTo(virtual.virtualCardId());
            assertThat(v.maskedNumber()).endsWith(virtual.number().substring(12));
            assertThat(v.status()).isEqualTo("ACTIVE");
            assertThat(v.merchant()).isEqualTo("Netflix");
        });
        assertThat(virtualCards.list(s.cardId())).singleElement()
                .satisfies(v -> assertThat(v.merchant()).isEqualTo("Netflix"));

        // a Netflix cobra no virtual (mesmo com o descritor diferente): continua a mesma assinatura
        RegisterPurchase.Output march = buyWithVirtual(s.cardId(), "NETFLIX.COM", "39.90", d(3, 15), virtual.number());
        assertThat(march.virtualCardId()).isEqualTo(virtual.virtualCardId());
        assertThat(cardSubscriptions.get(s.cardId(), netflix).charges()).hasSize(3);

        // o número vazou e alguém tentou usar em outro lugar: recusada, com aviso
        assertThatThrownBy(() -> buyWithVirtual(s.cardId(), "Loja Suspeita", "500.00", d(3, 16), virtual.number()))
                .isInstanceOf(BusinessRuleException.class).hasMessage("Cartão virtual exclusivo de Netflix");
        awaitUntil(() -> !notifications(s.customerId(), "CARD_PURCHASE_DECLINED").isEmpty(), Duration.ofSeconds(15));
        assertThat(notifications(s.customerId(), "CARD_PURCHASE_DECLINED")).singleElement().satisfies(n ->
                assertThat(n.message()).contains("Loja Suspeita").endsWith("foi recusada: Cartão virtual exclusivo de Netflix."));

        // apagar o virtual cancela de vez: a próxima cobrança é recusada
        VirtualCards.Output deleted = cardSubscriptions.deleteVirtualCard(s.cardId(), netflix);
        assertThat(deleted.status()).isEqualTo("DELETED");
        assertThatThrownBy(() -> buyWithVirtual(s.cardId(), "Netflix", "39.90", d(4, 15), virtual.number()))
                .isInstanceOf(BusinessRuleException.class).hasMessage("Cartão virtual foi apagado");
        // a cobrança de março veio como "NETFLIX.COM", mas o nome continua o da 1ª
        assertThat(cardSubscriptions.get(s.cardId(), netflix)).satisfies(sub -> {
            assertThat(sub.virtualCard()).isNull();
            assertThat(sub.name()).isEqualTo("Netflix");
        });
        assertThatThrownBy(() -> cardSubscriptions.deleteVirtualCard(s.cardId(), netflix))
                .isInstanceOf(NotFoundException.class).hasMessage("A assinatura não tem cartão virtual exclusivo");
        // e dá para criar outro (número novo)
        assertThat(cardSubscriptions.createVirtualCard(s.cardId(), netflix).number()).isNotEqualTo(virtual.number());
    }

    @Test
    void pausar_recusaAsCobrancasAteODia_voltaSozinha_eNaoQuebraAAssinatura() {
        Setup s = card();
        String resumedType = "CARD_SUBSCRIPTION_RESUMED";
        String upcoming = "CARD_SUBSCRIPTION_UPCOMING";
        String summary = "CARD_SUBSCRIPTION_SUMMARY";
        buy(s.cardId(), "Netflix", "39.90", d(1, 15));
        buy(s.cardId(), "Netflix", "39.90", d(2, 15)); // próxima: 15/03
        UUID netflix = named(s.cardId(), "Netflix").id();

        today(d(2, 20));
        assertThatThrownBy(() -> cardSubscriptions.pause(s.cardId(), netflix, d(4, 10)))
                .isInstanceOf(BusinessRuleException.class)
                .hasMessage("Crie o cartão virtual exclusivo da assinatura para poder pausar");
        VirtualCards.Details virtual = cardSubscriptions.createVirtualCard(s.cardId(), netflix);
        assertThatThrownBy(() -> cardSubscriptions.pause(s.cardId(), netflix, null))
                .isInstanceOf(com.kage.shared.domain.exception.ValidationException.class)
                .hasMessage("Informe quando a assinatura volta (resumeOn)");
        assertThatThrownBy(() -> cardSubscriptions.pause(s.cardId(), netflix, d(2, 20)))
                .isInstanceOf(com.kage.shared.domain.exception.ValidationException.class)
                .hasMessage("A assinatura tem de voltar depois de hoje");
        assertThatThrownBy(() -> cardSubscriptions.pause(s.cardId(), netflix, d(2, 20).plusDays(181)))
                .isInstanceOf(com.kage.shared.domain.exception.ValidationException.class)
                .hasMessage("Pausa de no máximo 180 dias");

        CardSubscriptions.Item paused = cardSubscriptions.pause(s.cardId(), netflix, d(4, 1));
        assertThat(paused.status()).isEqualTo("PAUSED");
        assertThat(paused.resumesOn()).isEqualTo(d(4, 1));
        assertThat(paused.virtualCard().status()).isEqualTo("BLOCKED");
        assertThat(paused.virtualCard().resumesOn()).isEqualTo(d(4, 1));
        assertThat(paused.nextChargeDate()).isEqualTo(d(4, 15)); // a de 15/03 cai na pausa
        // pausar de novo troca a data
        paused = cardSubscriptions.pause(s.cardId(), netflix, d(4, 10));
        assertThat(paused.resumesOn()).isEqualTo(d(4, 10));
        // pausada não entra no custo do mês
        CardSubscriptions.Output list = cardSubscriptions.list(s.cardId());
        assertThat(list.activeCount()).isZero();
        assertThat(list.monthlyTotal()).isEqualByComparingTo("0");

        today(d(3, 11));
        closeInvoice.execute(new CloseInvoice.Input(s.cardId(), "2035-03")); // a de 15/02 cobrou nela
        await(s.customerId(), summary, 1);

        // não lembra da cobrança de 15/03: ela vai ser recusada
        cardSubscriptions.runReminders(d(3, 13));
        // e ela é recusada, dizendo até quando
        assertThatThrownBy(() -> buyWithVirtual(s.cardId(), "Netflix", "39.90", d(3, 15), virtual.number()))
                .isInstanceOf(BusinessRuleException.class).hasMessage("Assinatura de Netflix pausada: volta em 10/04/2035");
        buy(s.cardId(), "Mercado", "300.00", d(3, 20)); // a fatura de abril só com o mercado

        today(d(4, 9));
        cardSubscriptions.runPauseEnds(d(4, 9)); // ainda não
        assertThat(cardSubscriptions.get(s.cardId(), netflix).status()).isEqualTo("PAUSED");

        today(d(4, 10));
        assertThat(cardSubscriptions.runPauseEnds(d(4, 10)).resumed()).isPositive();
        await(s.customerId(), resumedType, 1);
        assertThat(notifications(s.customerId(), resumedType)).singleElement().satisfies(n -> {
            assertThat(n.title()).isEqualTo("Assinatura retomada: Netflix");
            assertThat(n.message()).isEqualTo("A pausa acabou e o cartão virtual voltou a aceitar as cobranças de Netflix. "
                    + "Se ainda não quer, pause de novo pelo app.");
            assertThat(n.referenceId()).isEqualTo(netflix);
        });
        CardSubscriptions.Item back = cardSubscriptions.get(s.cardId(), netflix);
        assertThat(back.status()).isEqualTo("ACTIVE"); // 54 dias sem cobrar, mas 49 foram pausados
        assertThat(back.resumesOn()).isNull();
        assertThat(back.virtualCard().status()).isEqualTo("ACTIVE");
        assertThat(back.nextChargeDate()).isEqualTo(d(4, 15));

        // a fatura de abril ficou sem a Netflix, mas ela estava pausada: não "sumiu"
        today(d(4, 11));
        closeInvoice.execute(new CloseInvoice.Input(s.cardId(), "2035-04"));
        cardSubscriptions.runPauseEnds(d(4, 11)); // a mesma pausa não volta duas vezes
        // depois da pausa, o lembrete volta
        cardSubscriptions.runReminders(d(4, 12));
        await(s.customerId(), upcoming, 1);
        sleep(Duration.ofMillis(500));
        assertThat(notifications(s.customerId(), upcoming)).singleElement()
                .satisfies(n -> assertThat(n.title()).isEqualTo("Netflix cobra em 3 dias"));
        assertThat(notifications(s.customerId(), summary)).hasSize(1);
        assertThat(notifications(s.customerId(), resumedType)).hasSize(1);

        // a cobrança de abril passa e continua a mesma assinatura (o mês pulado não quebrou a sequência)
        buyWithVirtual(s.cardId(), "Netflix", "39.90", d(4, 15), virtual.number());
        assertThat(cardSubscriptions.get(s.cardId(), netflix)).satisfies(sub -> {
            assertThat(sub.charges()).hasSize(3);
            assertThat(sub.status()).isEqualTo("ACTIVE");
            assertThat(sub.nextChargeDate()).isEqualTo(d(5, 15));
        });

        // desistir da pausa: volta na hora
        today(d(4, 20));
        cardSubscriptions.pause(s.cardId(), netflix, d(6, 1));
        CardSubscriptions.Item resumed = cardSubscriptions.resume(s.cardId(), netflix);
        assertThat(resumed.status()).isEqualTo("ACTIVE");
        assertThat(resumed.resumesOn()).isNull();
        assertThat(resumed.virtualCard().status()).isEqualTo("ACTIVE");
        assertThatThrownBy(() -> cardSubscriptions.resume(s.cardId(), netflix))
                .isInstanceOf(NotFoundException.class).hasMessage("A assinatura não está pausada");

        // desbloquear o virtual na mão também acaba com a pausa
        cardSubscriptions.pause(s.cardId(), netflix, d(6, 1));
        assertThat(virtualCards.unblock(s.cardId(), virtual.virtualCardId()).resumesOn()).isNull();
        assertThat(cardSubscriptions.get(s.cardId(), netflix).status()).isEqualTo("ACTIVE");
        sleep(Duration.ofMillis(300));
        assertThat(notifications(s.customerId(), resumedType)).hasSize(1); // só a volta automática avisa
    }

    @Test
    void economia_somaAsCobrancasQueNaoVieram_pausandoECancelando() {
        Setup s = card();
        buy(s.cardId(), "Netflix", "39.90", d(1, 15));
        buy(s.cardId(), "Spotify", "21.90", d(1, 10));
        buy(s.cardId(), "Spotify", "21.90", d(2, 10));
        buy(s.cardId(), "Netflix", "39.90", d(2, 15));
        UUID netflix = named(s.cardId(), "Netflix").id();
        UUID spotify = named(s.cardId(), "Spotify").id();
        today(d(2, 20));
        VirtualCards.Details netflixVirtual = cardSubscriptions.createVirtualCard(s.cardId(), netflix);
        VirtualCards.Details spotifyVirtual = cardSubscriptions.createVirtualCard(s.cardId(), spotify);

        // pausou logo depois de criar o virtual, mas a Netflix ainda cobrava no físico: não economizou nada
        cardSubscriptions.pause(s.cardId(), netflix, d(3, 1));
        today(d(3, 2));
        cardSubscriptions.runPauseEnds(d(3, 2));
        CardSubscriptions.Savings none = cardSubscriptions.savings(s.cardId(), null);
        assertThat(none.year()).isEqualTo(2035);
        assertThat(none.saved()).isEqualByComparingTo("0");
        assertThat(none.subscriptions()).isEmpty();
        assertThat(none.message()).isEqualTo(
                "Nenhuma economia com assinaturas em 2035: pause ou cancele uma pelo cartão virtual exclusivo dela.");

        buyWithVirtual(s.cardId(), "Spotify", "21.90", d(3, 10), spotifyVirtual.number());
        buyWithVirtual(s.cardId(), "Netflix", "39.90", d(3, 15), netflixVirtual.number());
        today(d(3, 20));
        cardSubscriptions.deleteVirtualCard(s.cardId(), spotify); // cancelou o Spotify
        buyWithVirtual(s.cardId(), "Netflix", "44.90", d(4, 15), netflixVirtual.number()); // reajuste
        today(d(4, 20));
        cardSubscriptions.pause(s.cardId(), netflix, d(7, 20)); // pula maio, junho e julho

        today(d(6, 1));
        CardSubscriptions.Savings savings = cardSubscriptions.savings(s.cardId(), null);
        assertThat(savings.saved()).isEqualByComparingTo("88.70");
        assertThat(savings.savedByPausing()).isEqualByComparingTo("44.90");
        assertThat(savings.savedByCancelling()).isEqualByComparingTo("43.80");
        assertThat(savings.upcoming()).isEqualByComparingTo("89.80");
        assertThat(savings.savedAllTime()).isEqualByComparingTo("88.70");
        assertThat(savings.message()).isEqualTo("Você economizou R$ 88,70 em 2035 pausando e cancelando assinaturas. "
                + "Com as pausas em andamento, mais R$ 89,80.");
        assertThat(savings.subscriptions()).extracting(CardSubscriptions.SavingsItem::name).containsExactly("Netflix", "Spotify");
        assertThat(savings.subscriptions().get(0)).satisfies(n -> {
            assertThat(n.subscriptionId()).isEqualTo(netflix);
            assertThat(n.status()).isEqualTo("PAUSED");
            assertThat(n.saved()).isEqualByComparingTo("44.90"); // pelo valor reajustado
            assertThat(n.upcoming()).isEqualByComparingTo("89.80");
            assertThat(n.skippedCharges()).isEqualTo(1);
            assertThat(n.charges()).extracting(CardSubscriptions.SavedCharge::date, CardSubscriptions.SavedCharge::upcoming)
                    .containsExactly(org.assertj.core.groups.Tuple.tuple(d(5, 15), false),
                            org.assertj.core.groups.Tuple.tuple(d(6, 15), true),
                            org.assertj.core.groups.Tuple.tuple(d(7, 15), true));
        });
        assertThat(savings.subscriptions().get(1)).satisfies(sp -> {
            assertThat(sp.status()).isEqualTo("INACTIVE");
            assertThat(sp.saved()).isEqualByComparingTo("43.80");
            assertThat(sp.upcoming()).isEqualByComparingTo("0");
            assertThat(sp.charges()).extracting(CardSubscriptions.SavedCharge::date, CardSubscriptions.SavedCharge::reason)
                    .containsExactly(org.assertj.core.groups.Tuple.tuple(d(4, 10), "CANCELLED"),
                            org.assertj.core.groups.Tuple.tuple(d(5, 10), "CANCELLED"));
        });

        // outro ano: nada; ano fora do alcance: erro
        assertThat(cardSubscriptions.savings(s.cardId(), 2034).subscriptions()).isEmpty();
        assertThat(cardSubscriptions.savings(s.cardId(), 2034).savedAllTime()).isEqualByComparingTo("88.70");
        assertThatThrownBy(() -> cardSubscriptions.savings(s.cardId(), 2037))
                .isInstanceOf(com.kage.shared.domain.exception.ValidationException.class).hasMessage("Ano inválido: 2037");

        // "não é assinatura" sai da economia
        cardSubscriptions.dismiss(s.cardId(), spotify);
        assertThat(cardSubscriptions.savings(s.cardId(), null).saved()).isEqualByComparingTo("44.90");
        assertThat(cardSubscriptions.savings(s.cardId(), null).message()).isEqualTo(
                "Você economizou R$ 44,90 em 2035 pausando assinaturas. Com as pausas em andamento, mais R$ 89,80.");
    }

    @Test
    void faturaFechou_avisaQuantoEconomizouNela_comOTotalDoAno() {
        String type = "CARD_SUBSCRIPTION_SAVINGS";
        Setup s = card();
        buy(s.cardId(), "Spotify", "21.90", d(1, 10));
        buy(s.cardId(), "Netflix", "39.90", d(1, 15));
        buy(s.cardId(), "Spotify", "21.90", d(2, 10));
        buy(s.cardId(), "Netflix", "39.90", d(2, 15));
        UUID netflix = named(s.cardId(), "Netflix").id();
        UUID spotify = named(s.cardId(), "Spotify").id();
        today(d(2, 20));
        VirtualCards.Details netflixVirtual = cardSubscriptions.createVirtualCard(s.cardId(), netflix);
        VirtualCards.Details spotifyVirtual = cardSubscriptions.createVirtualCard(s.cardId(), spotify);
        buyWithVirtual(s.cardId(), "Spotify", "21.90", d(3, 10), spotifyVirtual.number());
        buyWithVirtual(s.cardId(), "Netflix", "39.90", d(3, 15), netflixVirtual.number());
        today(d(3, 20));
        cardSubscriptions.deleteVirtualCard(s.cardId(), spotify); // cancelou: 10/04, 10/05... não vêm
        cardSubscriptions.pause(s.cardId(), netflix, d(5, 20));   // pausou: 15/04 e 15/05 não vêm
        buy(s.cardId(), "Mercado", "100.00", d(3, 21));
        buy(s.cardId(), "Mercado", "100.00", d(4, 21));

        for (String month : List.of("2035-02", "2035-03")) {
            today(LocalDate.parse(month + "-11"));
            closeInvoice.execute(new CloseInvoice.Input(s.cardId(), month));
        }
        // de 11/03 a 10/04: só o Spotify deixou de cobrar
        today(d(4, 11));
        closeInvoice.execute(new CloseInvoice.Input(s.cardId(), "2035-04"));
        await(s.customerId(), type, 1);
        assertThat(notifications(s.customerId(), type)).singleElement().satisfies(n -> {
            assertThat(n.title()).isEqualTo("Você economizou R$ 21,90 com assinaturas na fatura de 04/2035");
            assertThat(n.message()).isEqualTo("Não cobrou nesta fatura: Spotify (cancelada, R$ 21,90).");
        });

        // de 11/04 a 10/05: os dois, e o total do ano
        today(d(5, 11));
        closeInvoice.execute(new CloseInvoice.Input(s.cardId(), "2035-05"));
        await(s.customerId(), type, 2);
        assertThat(notifications(s.customerId(), type)).filteredOn(n -> n.title().contains("05/2035")).singleElement()
                .satisfies(n -> {
                    assertThat(n.title()).isEqualTo("Você economizou R$ 61,80 com assinaturas na fatura de 05/2035");
                    assertThat(n.message()).isEqualTo("Não cobraram nesta fatura: Netflix (pausada, R$ 39,90) e "
                            + "Spotify (cancelada, R$ 21,90). Em 2035, você já economizou R$ 83,70.");
                });
        sleep(Duration.ofMillis(500));
        assertThat(notifications(s.customerId(), type)).hasSize(2); // as de fevereiro e março não avisaram
    }

    @Test
    void faturaFechou_resumoDasAssinaturas_quantoMudouEQuaisNaoVieram() {
        Setup s = card(); // fecha dia 10: a fatura de fevereiro vai de 11/01 a 10/02
        String summary = "CARD_SUBSCRIPTION_SUMMARY";
        buy(s.cardId(), "Netflix", "39.90", d(1, 5));
        buy(s.cardId(), "Spotify", "21.90", d(1, 7));
        buy(s.cardId(), "Clube do Vinho", "149.00", d(1, 8));
        buy(s.cardId(), "Netflix", "39.90", d(2, 5));
        buy(s.cardId(), "Spotify", "21.90", d(2, 7));
        buy(s.cardId(), "Clube do Vinho", "149.00", d(2, 8));
        buy(s.cardId(), "Mercado", "412.30", d(2, 9)); // não é assinatura
        cardSubscriptions.dismiss(s.cardId(), named(s.cardId(), "Clube do Vinho").id()); // dispensada: fora do resumo
        buy(s.cardId(), "Netflix", "44.90", d(3, 5)); // reajuste; o Spotify não veio em março

        today(d(2, 11));
        closeInvoice.execute(new CloseInvoice.Input(s.cardId(), "2035-02"));
        await(s.customerId(), summary, 1);
        assertThat(notifications(s.customerId(), summary)).singleElement().satisfies(n -> {
            assertThat(n.title()).isEqualTo("Suas assinaturas na fatura de 02/2035");
            assertThat(n.message()).isEqualTo("2 assinaturas somaram R$ 61,80 nesta fatura (R$ 741,60 por ano).");
        });

        today(d(3, 11));
        closeInvoice.execute(new CloseInvoice.Input(s.cardId(), "2035-03"));
        await(s.customerId(), summary, 2);
        assertThat(notifications(s.customerId(), summary)).anySatisfy(n -> {
            assertThat(n.title()).isEqualTo("Suas assinaturas na fatura de 03/2035");
            assertThat(n.message()).isEqualTo("1 assinatura somou R$ 44,90 nesta fatura (R$ 538,80 por ano). Mudou de "
                    + "valor: Netflix (+12,5%). Sem cobrança nesta fatura: Spotify (pode ter sido cancelada).");
        });

        // a de abril não tem assinatura nenhuma, e a de março já avisou do Spotify: nada a dizer sobre ele de novo;
        // a Netflix, que cobrou em março, também não veio
        buy(s.cardId(), "Mercado", "300.00", d(3, 20)); // a fatura de abril só com o mercado
        today(d(4, 11));
        closeInvoice.execute(new CloseInvoice.Input(s.cardId(), "2035-04"));
        await(s.customerId(), summary, 3);
        assertThat(notifications(s.customerId(), summary)).anySatisfy(n -> assertThat(n.message())
                .isEqualTo("Nenhuma assinatura cobrou nesta fatura. Sem cobrança nesta fatura: Netflix (pode ter sido cancelada)."));
    }

    @Test
    void cartaoSemAssinatura_naoRecebeResumo() {
        Setup s = card();
        buy(s.cardId(), "Mercado", "412.30", d(1, 20));
        buy(s.cardId(), "Mercado", "388.15", d(2, 5));
        today(d(2, 11));
        closeInvoice.execute(new CloseInvoice.Input(s.cardId(), "2035-02"));
        sleep(Duration.ofMillis(800));
        assertThat(notifications(s.customerId(), "CARD_SUBSCRIPTION_SUMMARY")).isEmpty();
    }

    @Test
    void renomear_valeNaListaNosAvisosENoCartaoVirtual_eDaParaVoltar() {
        Setup s = card();
        buy(s.cardId(), "PAYPAL *NFLX 0123", "55.90", d(1, 10));
        buy(s.cardId(), "PAYPAL *NFLX 0456", "55.90", d(2, 10));
        UUID id = cardSubscriptions.list(s.cardId()).subscriptions().get(0).id();

        CardSubscriptions.Item renamed = cardSubscriptions.rename(s.cardId(), id, "  Netflix   Família ");
        assertThat(renamed.name()).isEqualTo("Netflix Família");
        assertThat(renamed.defaultName()).isEqualTo("PAYPAL *NFLX 0123");
        assertThat(renamed.renamed()).isTrue();
        assertThat(cardSubscriptions.list(s.cardId()).subscriptions()).singleElement()
                .satisfies(sub -> assertThat(sub.name()).isEqualTo("Netflix Família"));

        // os avisos usam o nome dado
        buy(s.cardId(), "PAYPAL *NFLX 0789", "59.90", d(3, 10));
        await(s.customerId(), 1);
        assertThat(alerts(s.customerId())).singleElement().satisfies(n -> {
            assertThat(n.title()).isEqualTo("Assinatura mais cara: Netflix Família");
            assertThat(n.message()).startsWith("A cobrança de Netflix Família subiu de R$ 55,90 para R$ 59,90");
        });
        // e o cartão virtual exclusivo também
        VirtualCards.Details virtual = cardSubscriptions.createVirtualCard(s.cardId(), id);
        assertThat(virtual.nickname()).isEqualTo("Netflix Família");
        assertThat(virtual.merchant()).isEqualTo("Netflix Família");

        // renomear de novo, com o virtual já criado: ele acompanha (nome e estabelecimento mostrado)
        CardSubscriptions.Item again = cardSubscriptions.rename(s.cardId(), id, "Netflix da Casa");
        assertThat(again.virtualCard()).satisfies(v -> {
            assertThat(v.nickname()).isEqualTo("Netflix da Casa");
            assertThat(v.merchant()).isEqualTo("Netflix da Casa");
            assertThat(v.virtualCardId()).isEqualTo(virtual.virtualCardId());
        });
        // e continua só aceitando a Netflix (a chave não mudou)
        assertThat(buyWithVirtual(s.cardId(), "PAYPAL *NFLX 0999", "59.90", d(4, 10), virtual.number()).virtualCardId())
                .isEqualTo(virtual.virtualCardId());
        assertThatThrownBy(() -> buyWithVirtual(s.cardId(), "Outra Loja", "10.00", d(4, 11), virtual.number()))
                .isInstanceOf(BusinessRuleException.class).hasMessage("Cartão virtual exclusivo de Netflix da Casa");

        // renomear só o virtual: o apelido muda, a assinatura não
        VirtualCards.Output nick = virtualCards.rename(s.cardId(), virtual.virtualCardId(), "  Cartão   da TV ");
        assertThat(nick.nickname()).isEqualTo("Cartão da TV");
        assertThat(nick.merchant()).isEqualTo("Netflix da Casa");
        assertThat(cardSubscriptions.get(s.cardId(), id).name()).isEqualTo("Netflix da Casa");
        assertThatThrownBy(() -> virtualCards.rename(s.cardId(), virtual.virtualCardId(), " "))
                .isInstanceOf(com.kage.shared.domain.exception.ValidationException.class);
        assertThatThrownBy(() -> virtualCards.rename(s.cardId(), virtual.virtualCardId(), "x".repeat(31)))
                .isInstanceOf(com.kage.shared.domain.exception.ValidationException.class);

        CardSubscriptions.Item reset = cardSubscriptions.resetName(s.cardId(), id);
        assertThat(reset.name()).isEqualTo("PAYPAL *NFLX 0123");
        assertThat(reset.renamed()).isFalse();
        assertThat(reset.virtualCard().nickname()).isEqualTo("PAYPAL *NFLX 0123");
        assertThat(reset.virtualCard().merchant()).isEqualTo("PAYPAL *NFLX 0123");

        // apagado não muda mais de nome
        cardSubscriptions.deleteVirtualCard(s.cardId(), id);
        assertThatThrownBy(() -> virtualCards.rename(s.cardId(), virtual.virtualCardId(), "Outro"))
                .isInstanceOf(BusinessRuleException.class).hasMessage("Cartão virtual já foi apagado");
        // sem virtual vivo: só a assinatura muda
        assertThat(cardSubscriptions.rename(s.cardId(), id, "Sem virtual").virtualCard()).isNull();
        cardSubscriptions.resetName(s.cardId(), id);
        assertThatThrownBy(() -> cardSubscriptions.resetName(s.cardId(), id))
                .isInstanceOf(NotFoundException.class).hasMessage("A assinatura não foi renomeada");
        assertThatThrownBy(() -> cardSubscriptions.rename(s.cardId(), id, " "))
                .isInstanceOf(com.kage.shared.domain.exception.ValidationException.class)
                .hasMessage("Informe o nome da assinatura");
        assertThatThrownBy(() -> cardSubscriptions.rename(s.cardId(), id, "x".repeat(41)))
                .isInstanceOf(com.kage.shared.domain.exception.ValidationException.class);
        assertThatThrownBy(() -> cardSubscriptions.rename(s.cardId(), UUID.randomUUID(), "Outro"))
                .isInstanceOf(NotFoundException.class);
    }

    @Test
    void segundaCobrancaIgual_avisaQueEAssinaturaNova_umaVezSo() {
        Setup s = card();
        String detected = "CARD_SUBSCRIPTION_DETECTED";
        buy(s.cardId(), "Netflix", "39.90", d(1, 15));
        buy(s.cardId(), "Mercado", "300.00", d(1, 16));
        buy(s.cardId(), "Mercado", "300.00", d(1, 20)); // mesmo valor, mas 4 dias depois: não é mensal
        sleep(Duration.ofMillis(500));
        assertThat(notifications(s.customerId(), detected)).isEmpty();

        buy(s.cardId(), "Netflix", "39.90", d(2, 15));
        await(s.customerId(), detected, 1);
        assertThat(notifications(s.customerId(), detected)).singleElement().satisfies(n -> {
            assertThat(n.title()).isEqualTo("Nova assinatura: Netflix");
            assertThat(n.message()).isEqualTo("Netflix cobrou R$ 39,90 de novo, um mês depois: parece uma assinatura. "
                    + "São R$ 478,80 por ano, e a próxima cobrança deve vir em 15/03. Se não for assinatura, tire da "
                    + "lista no app.");
        });

        // as seguintes (iguais ou reajustadas) não são assinatura nova
        buy(s.cardId(), "Netflix", "39.90", d(3, 15));
        buy(s.cardId(), "Netflix", "44.90", d(4, 15));
        await(s.customerId(), TYPE, 1);
        assertThat(notifications(s.customerId(), detected)).hasSize(1);

        // em dólar, o valor na moeda
        buy(s.cardId(), "Streamly", "10.00", d(1, 3), 1, "USD");
        buy(s.cardId(), "Streamly", "10.00", d(2, 3), 1, "USD");
        await(s.customerId(), detected, 2);
        assertThat(notifications(s.customerId(), detected)).anySatisfy(n -> assertThat(n.message())
                .startsWith("Streamly cobrou USD 10,00 de novo, um mês depois: parece uma assinatura. São R$ 710,40 por ano"));
    }

    @Test
    void lembreteAteTresDiasAntes_umaVezPorCobranca_semDispensadas() {
        Setup s = card();
        String upcoming = "CARD_SUBSCRIPTION_UPCOMING";
        buy(s.cardId(), "Netflix", "39.90", d(1, 15));
        buy(s.cardId(), "Netflix", "39.90", d(2, 15)); // próxima: 15/03
        buy(s.cardId(), "Streamly", "10.00", d(1, 3), 1, "USD");
        buy(s.cardId(), "Streamly", "10.00", d(2, 3), 1, "USD"); // próxima: 03/03
        buy(s.cardId(), "Clube do Vinho", "149.00", d(1, 10));
        buy(s.cardId(), "Clube do Vinho", "149.00", d(2, 10)); // próxima: 10/03, mas não é assinatura
        cardSubscriptions.dismiss(s.cardId(), named(s.cardId(), "Clube do Vinho").id());

        cardSubscriptions.runReminders(d(3, 3));
        await(s.customerId(), upcoming, 1);
        assertThat(notifications(s.customerId(), upcoming)).singleElement().satisfies(n -> {
            assertThat(n.title()).isEqualTo("Streamly cobra hoje");
            assertThat(n.message()).isEqualTo("A próxima cobrança de Streamly, de USD 10,00 (cerca de R$ 59,20 com IOF), "
                    + "deve vir em 03/03 no seu cartão. Se não usa mais, cancele com o estabelecimento antes.");
        });

        cardSubscriptions.runReminders(d(3, 10)); // o Clube foi dispensado; a Netflix ainda está a 5 dias
        cardSubscriptions.runReminders(d(3, 11)); // 4 dias
        sleep(Duration.ofMillis(500));
        assertThat(notifications(s.customerId(), upcoming)).hasSize(1);

        cardSubscriptions.runReminders(d(3, 12));
        await(s.customerId(), upcoming, 2);
        cardSubscriptions.runReminders(d(3, 13)); // a mesma cobrança: não lembra de novo
        sleep(Duration.ofMillis(500));
        assertThat(notifications(s.customerId(), upcoming)).hasSize(2).anySatisfy(n -> {
            assertThat(n.title()).isEqualTo("Netflix cobra em 3 dias");
            assertThat(n.message()).isEqualTo("A próxima cobrança de Netflix, de R$ 39,90, deve vir em 15/03 no seu "
                    + "cartão. Se não usa mais, cancele com o estabelecimento antes.");
        });

        // veio a de março: a de abril lembra de novo, na véspera
        buy(s.cardId(), "Netflix", "39.90", d(3, 15));
        cardSubscriptions.runReminders(d(4, 14));
        await(s.customerId(), upcoming, 3);
        assertThat(notifications(s.customerId(), upcoming)).anySatisfy(n ->
                assertThat(n.title()).isEqualTo("Netflix cobra amanhã"));
    }

    @Test
    void teto_avisaQuandoAssinaturaNovaOuReajustePassaDele() {
        Setup s = card();
        String capType = "CARD_SUBSCRIPTION_CAP_EXCEEDED";
        buy(s.cardId(), "Netflix", "39.90", d(1, 15));
        buy(s.cardId(), "Netflix", "39.90", d(2, 15));

        assertThat(cardSubscriptions.list(s.cardId()).cap()).isNull();
        assertThatThrownBy(() -> cardSubscriptions.cap(s.cardId()))
                .isInstanceOf(NotFoundException.class).hasMessage("Sem teto para as assinaturas");
        assertThatThrownBy(() -> cardSubscriptions.removeCap(s.cardId()))
                .isInstanceOf(NotFoundException.class).hasMessage("Sem teto para as assinaturas");
        assertThatThrownBy(() -> cardSubscriptions.setCap(s.cardId(), null))
                .isInstanceOf(com.kage.shared.domain.exception.ValidationException.class).hasMessage("Teto deve ser maior que zero");
        assertThatThrownBy(() -> cardSubscriptions.setCap(s.cardId(), BigDecimal.ZERO))
                .isInstanceOf(com.kage.shared.domain.exception.ValidationException.class).hasMessage("Teto deve ser maior que zero");
        assertThatThrownBy(() -> cardSubscriptions.setCap(s.cardId(), new BigDecimal("10.001")))
                .isInstanceOf(com.kage.shared.domain.exception.ValidationException.class)
                .hasMessage("Teto com no máximo 2 casas decimais");
        assertThatThrownBy(() -> cardSubscriptions.setCap(s.cardId(), new BigDecimal("100000.01")))
                .isInstanceOf(com.kage.shared.domain.exception.ValidationException.class)
                .hasMessage("Teto de até R$ 100.000,00 por mês");
        assertThatThrownBy(() -> cardSubscriptions.setCap(UUID.randomUUID(), BigDecimal.TEN))
                .isInstanceOf(NotFoundException.class);

        CardSubscriptions.Cap cap = cardSubscriptions.setCap(s.cardId(), new BigDecimal("100.00"));
        assertThat(cap.amount()).isEqualByComparingTo("100.00");
        assertThat(cap.monthlyTotal()).isEqualByComparingTo("39.90");
        assertThat(cap.remaining()).isEqualByComparingTo("60.10");
        assertThat(cap.usagePercent()).isEqualTo(39);
        assertThat(cap.status()).isEqualTo("OK");

        buy(s.cardId(), "Spotify", "21.90", d(1, 20));
        buy(s.cardId(), "Spotify", "21.90", d(2, 20));
        buy(s.cardId(), "Clube do Café", "30.00", d(1, 22));
        buy(s.cardId(), "Clube do Café", "30.00", d(2, 22)); // 91,80: perto, mas dentro do teto
        assertThat(cardSubscriptions.list(s.cardId()).cap()).satisfies(c -> {
            assertThat(c.monthlyTotal()).isEqualByComparingTo("91.80");
            assertThat(c.usagePercent()).isEqualTo(91);
            assertThat(c.status()).isEqualTo("WARNING");
        });
        // um teto abaixo do total vale, sem aviso (o aviso é para o que entra depois)
        assertThat(cardSubscriptions.setCap(s.cardId(), new BigDecimal("50"))).satisfies(c -> {
            assertThat(c.status()).isEqualTo("EXCEEDED");
            assertThat(c.remaining()).isEqualByComparingTo("-41.80");
            assertThat(c.usagePercent()).isEqualTo(183);
        });
        cardSubscriptions.setCap(s.cardId(), new BigDecimal("100.00"));
        sleep(Duration.ofMillis(500));
        assertThat(notifications(s.customerId(), capType)).isEmpty();

        // o reajuste da Netflix passa do teto
        buy(s.cardId(), "Netflix", "49.90", d(3, 15));
        await(s.customerId(), capType, 1);
        assertThat(notifications(s.customerId(), capType)).singleElement().satisfies(n -> {
            assertThat(n.title()).isEqualTo("Assinaturas acima do teto");
            assertThat(n.message()).isEqualTo("Com o reajuste de Netflix (+R$ 10,00 por mês), suas assinaturas passaram "
                    + "do teto de R$ 100,00: somam R$ 101,80 por mês, R$ 1,80 acima. Sem Spotify (R$ 21,90 por mês), o "
                    + "total volta para R$ 79,90, dentro do teto: pause pelo cartão virtual exclusivo dela ou cancele com "
                    + "o estabelecimento.");
        });
        // a sugestão: a mais barata que basta (Spotify 21,90 cobre os 1,80; o Clube, 30,00, também, mas custa mais)
        CardSubscriptions.Cap exceeded = cardSubscriptions.cap(s.cardId());
        assertThat(exceeded.status()).isEqualTo("EXCEEDED");
        UUID spotify = named(s.cardId(), "Spotify").id();
        assertThat(exceeded.suggestion()).satisfies(sg -> {
            assertThat(sg.subscriptionId()).isEqualTo(spotify);
            assertThat(sg.name()).isEqualTo("Spotify");
            assertThat(sg.monthlyCost()).isEqualByComparingTo("21.90");
            assertThat(sg.totalAfter()).isEqualByComparingTo("79.90");
            assertThat(sg.withinCap()).isTrue();
            assertThat(sg.canPause()).isFalse();
        });
        // com o virtual exclusivo, dá para pausar pelo app
        cardSubscriptions.createVirtualCard(s.cardId(), spotify);
        assertThat(cardSubscriptions.cap(s.cardId()).suggestion().canPause()).isTrue();

        // já acima, uma assinatura nova avisa de novo
        buy(s.cardId(), "Academia", "99.90", d(2, 25));
        buy(s.cardId(), "Academia", "99.90", d(3, 25));
        await(s.customerId(), capType, 2);
        assertThat(notifications(s.customerId(), capType)).anySatisfy(n -> assertThat(n.message())
                .isEqualTo("Com a nova assinatura Academia (R$ 99,90 por mês), suas assinaturas continuam acima do teto "
                        + "de R$ 100,00: somam R$ 201,70 por mês, R$ 101,70 acima. Sem Academia (R$ 99,90 por mês), o "
                        + "total cai para R$ 101,80: pause pelo cartão virtual exclusivo dela ou cancele com o estabelecimento."));
        // nenhuma sozinha basta: a mais cara

        // baixar de preço não avisa; sem teto, nada avisa
        buy(s.cardId(), "Netflix", "39.90", d(4, 15));
        cardSubscriptions.removeCap(s.cardId());
        assertThat(cardSubscriptions.list(s.cardId()).cap()).isNull();
        buy(s.cardId(), "Academia", "129.90", d(4, 25));
        await(s.customerId(), TYPE, 3); // os avisos de valor saíram: os do teto já teriam saído junto
        sleep(Duration.ofMillis(500));
        assertThat(notifications(s.customerId(), capType)).hasSize(2);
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
