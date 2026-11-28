package com.kage.payment;

import com.kage.AbstractIntegrationTest;
import com.kage.account.application.usecase.DepositAccount;
import com.kage.notification.application.usecase.ListNotifications;
import com.kage.payment.application.usecase.PixCharges;
import com.kage.payment.application.usecase.PixCopyPaste;
import com.kage.payment.application.usecase.PixSplits;
import com.kage.payment.application.usecase.RegisterPixKey;
import com.kage.payment.domain.enums.PixKeyType;
import com.kage.payment.domain.enums.PixTransactionStatus;
import com.kage.payment.domain.repository.PixTransactionRepository;
import com.kage.payment.domain.service.BillSplitPolicy;
import com.kage.shared.domain.exception.BusinessRuleException;
import com.kage.shared.domain.exception.NotFoundException;
import com.kage.shared.domain.exception.ValidationException;
import com.kage.shared.domain.pix.PixBrCode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Dividir a conta com PIX, com Postgres e RabbitMQ reais: quem organiza divide, cada um paga a sua parte
 * pelo copia e cola, e quem organizou é avisado quando todos pagaram.
 */
class PixSplitsIntegrationTest extends AbstractIntegrationTest {

    @Autowired PixSplits pixSplits;
    @Autowired PixCharges pixCharges;
    @Autowired PixCopyPaste pixCopyPaste;
    @Autowired RegisterPixKey registerPixKey;
    @Autowired DepositAccount depositAccount;
    @Autowired PixTransactionRepository pixTransactionRepository;
    @Autowired ListNotifications listNotifications;

    private record Organizer(UUID customerId, UUID accountId, String key) {}

    private Organizer organizer() {
        UUID customerId = newActiveCustomerId();
        UUID accountId = newAccountIdFor(customerId);
        String key = "divide-" + UUID.randomUUID();
        registerPixKey.execute(new RegisterPixKey.Input(accountId, PixKeyType.RANDOM, key));
        return new Organizer(customerId, accountId, key);
    }

    private UUID payer() {
        UUID accountId = newAccountIdFor(newActiveCustomerId());
        depositAccount.execute(new DepositAccount.Input(accountId, new BigDecimal("500.00")));
        return accountId;
    }

    private UUID pay(String code) {
        UUID tx = pixCopyPaste.pay(payer(), code, null, null).transactionId();
        awaitUntil(() -> pixTransactionRepository.findById(tx)
                .map(t -> t.getStatus() == PixTransactionStatus.COMPLETED).orElse(false), Duration.ofSeconds(15));
        return tx;
    }

    private List<ListNotifications.Item> notifications(UUID customerId, String type) {
        return listNotifications.execute(new ListNotifications.Input(customerId, false)).notifications().stream()
                .filter(n -> n.type().equals(type)).toList();
    }

    private static BillSplitPolicy.Participant p(String name) {
        return new BillSplitPolicy.Participant(name, null);
    }

    @Test
    void cadaUmPagaASuaParte_eQuemOrganizouEAvisadoQuandoTodosPagaram() {
        Organizer o = organizer();
        PixSplits.SplitView split = pixSplits.create(o.accountId(), o.key(), "Pizza de sexta", new BigDecimal("100"), null,
                null, List.of(p("Ana"), p("Bruno")));
        assertThat(split.status()).isEqualTo("OPEN");
        assertThat(split.total()).isEqualByComparingTo("100.00");
        assertThat(split.ownerAmount()).as("quem organizou também comeu").isEqualByComparingTo("33.33");
        assertThat(split.pending()).isEqualByComparingTo("66.67");
        assertThat(split.participants()).extracting(PixSplits.PartView::name).containsExactly("Ana", "Bruno");
        PixSplits.PartView ana = split.participants().get(0);
        PixSplits.PartView bruno = split.participants().get(1);
        assertThat(ana.amount()).isEqualByComparingTo("33.34");
        assertThat(bruno.amount()).isEqualByComparingTo("33.33");

        // cada parte é uma cobrança PIX de uso único, com o valor e "descrição - nome"
        PixBrCode.Parsed parsed = PixBrCode.parse(ana.pixCopyPaste());
        assertThat(parsed.amount()).isEqualByComparingTo("33.34");
        assertThat(parsed.info()).isEqualTo("Pizza de sexta - Ana");
        assertThat(parsed.singleUse()).isTrue();
        assertThat(pixCharges.get(ana.chargeId()).singleUse()).isTrue();

        pay(ana.pixCopyPaste());
        PixSplits.SplitView half = pixSplits.get(split.id());
        assertThat(half.status()).isEqualTo("OPEN");
        assertThat(half.paidCount()).isEqualTo(1);
        assertThat(half.received()).isEqualByComparingTo("33.34");
        assertThat(half.pending()).isEqualByComparingTo("33.33");
        assertThat(half.participants().get(0)).satisfies(part -> {
            assertThat(part.status()).isEqualTo("PAID");
            assertThat(part.payerName()).isEqualTo("Cliente de Teste");
            assertThat(part.paidAt()).isNotNull();
        });
        assertThat(half.participants().get(1).status()).isEqualTo("OPEN");

        pay(bruno.pixCopyPaste());
        awaitUntil(() -> !notifications(o.customerId(), "PIX_SPLIT_COMPLETED").isEmpty(), Duration.ofSeconds(15));
        PixSplits.SplitView done = pixSplits.get(split.id());
        assertThat(done.status()).isEqualTo("COMPLETED");
        assertThat(done.received()).isEqualByComparingTo("66.67");
        assertThat(done.pending()).isEqualByComparingTo("0");
        assertThat(done.completedAt()).isNotNull();

        assertThat(notifications(o.customerId(), "PIX_SPLIT_COMPLETED")).singleElement().satisfies(n -> {
            assertThat(n.title()).isEqualTo("Conta dividida: todos pagaram");
            assertThat(n.message()).isEqualTo("As 2 pessoas pagaram suas partes de \"Pizza de sexta\": R$ 66,67 recebidos.");
        });
        // e o "Cobrança paga" de cada parte, como em qualquer cobrança
        awaitUntil(() -> notifications(o.customerId(), "PIX_CHARGE_PAID").size() >= 2, Duration.ofSeconds(15));
        assertThat(notifications(o.customerId(), "PIX_CHARGE_PAID")).extracting(ListNotifications.Item::message)
                .anyMatch(m -> m.contains("de sua cobrança \"Pizza de sexta - Ana\""));

        assertThatThrownBy(() -> pixSplits.cancel(split.id())).isInstanceOf(BusinessRuleException.class)
                .hasMessage("Todos já pagaram sua parte");
        assertThat(pixSplits.list(o.accountId())).extracting(PixSplits.SplitView::id).containsExactly(split.id());
    }

    @Test
    void cancelar_asPartesNaoPagasDeixamDeSerPagas_aPagaContinuaPaga() {
        Organizer o = organizer();
        PixSplits.SplitView split = pixSplits.create(o.accountId(), o.key(), "Churrasco", new BigDecimal("300"), false, 7,
                List.of(new BillSplitPolicy.Participant("Ana", new BigDecimal("120")), p("Bruno"), p("Caio")));
        assertThat(split.ownerAmount()).isNull();
        assertThat(split.participants()).extracting(PixSplits.PartView::amount)
                .usingElementComparator(BigDecimal::compareTo)
                .containsExactly(new BigDecimal("120"), new BigDecimal("90"), new BigDecimal("90"));
        assertThat(split.expiresAt()).isNotNull();

        pay(split.participants().get(0).pixCopyPaste());
        PixSplits.SplitView cancelled = pixSplits.cancel(split.id());
        assertThat(cancelled.status()).isEqualTo("CANCELLED");
        assertThat(cancelled.participants()).extracting(PixSplits.PartView::status)
                .containsExactly("PAID", "CANCELLED", "CANCELLED");
        assertThat(cancelled.received()).isEqualByComparingTo("120.00");
        assertThat(pixCopyPaste.read(split.participants().get(1).pixCopyPaste()).notPayableReason())
                .isEqualTo("Cobrança cancelada por quem está cobrando");
        assertThatThrownBy(() -> pixSplits.cancel(split.id())).isInstanceOf(BusinessRuleException.class)
                .hasMessage("A divisão já foi cancelada");
        sleep(Duration.ofMillis(500));
        assertThat(notifications(o.customerId(), "PIX_SPLIT_COMPLETED")).isEmpty();
    }

    @Test
    void validacoes_naoCriamNenhumaCobranca() {
        Organizer o = organizer();
        List<BillSplitPolicy.Participant> two = List.of(p("Ana"), p("Bruno"));
        assertThatThrownBy(() -> pixSplits.create(o.accountId(), o.key(), " ", BigDecimal.TEN, null, null, two))
                .isInstanceOf(ValidationException.class).hasMessage("Informe o que está sendo dividido");
        assertThatThrownBy(() -> pixSplits.create(o.accountId(), o.key(), "X".repeat(41), BigDecimal.TEN, null, null, two))
                .isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> pixSplits.create(o.accountId(), o.key(), "Pizza", null, null, null, two))
                .isInstanceOf(ValidationException.class).hasMessage("Informe o total da conta");
        assertThatThrownBy(() -> pixSplits.create(o.accountId(), o.key(), "Pizza", BigDecimal.TEN, null, 400, two))
                .isInstanceOf(ValidationException.class).hasMessage("Validade de 1 a 365 dias");
        // chave de outra conta: a primeira cobrança falha e nada fica gravado
        Organizer other = organizer();
        assertThatThrownBy(() -> pixSplits.create(o.accountId(), other.key(), "Pizza", BigDecimal.TEN, null, null, two))
                .isInstanceOf(NotFoundException.class);
        assertThat(pixSplits.list(o.accountId())).isEmpty();
        assertThat(pixCharges.list(o.accountId())).isEmpty();
        assertThatThrownBy(() -> pixSplits.get(UUID.randomUUID())).isInstanceOf(NotFoundException.class)
                .hasMessage("Divisão não encontrada");
    }
}
