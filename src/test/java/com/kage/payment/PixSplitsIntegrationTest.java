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

    private record Contact(UUID customerId, UUID accountId, String key) {}

    /** Outro cliente Kage, com saldo e chave PIX (nos testes, todo cliente se chama "Cliente de Teste"). */
    private Contact contact() {
        UUID customerId = newActiveCustomerId();
        UUID accountId = newAccountIdFor(customerId);
        depositAccount.execute(new DepositAccount.Input(accountId, new BigDecimal("500.00")));
        String key = "amigo-" + UUID.randomUUID();
        registerPixKey.execute(new RegisterPixKey.Input(accountId, PixKeyType.RANDOM, key));
        return new Contact(customerId, accountId, key);
    }

    private void await(UUID customerId, String type, int count) {
        awaitUntil(() -> notifications(customerId, type).size() >= count, Duration.ofSeconds(15));
    }

    @Test
    void contatoKage_recebeOPedidoNoApp_veASuaParte_ePagaComUmToque() {
        Organizer o = organizer();
        Contact bia = contact();
        Contact caio = contact();
        PixSplits.SplitView split = pixSplits.create(o.accountId(), o.key(), "Churrasco", new BigDecimal("90"), false, 2,
                List.of(new BillSplitPolicy.Participant(null, null, bia.key()), // sem nome: o do cadastro
                        new BillSplitPolicy.Participant("Caio", null, "  " + caio.key() + " "),
                        p("Davi")));
        assertThat(split.participants()).extracting(PixSplits.PartView::name).containsExactly("Cliente", "Caio", "Davi");
        assertThat(split.participants()).extracting(PixSplits.PartView::kageContact).containsExactly(true, true, false);
        String until = split.expiresAt().format(java.time.format.DateTimeFormatter.ofPattern("dd/MM"));

        // o pedido chega no app de quem é cliente Kage
        await(bia.customerId(), "PIX_SPLIT_REQUESTED", 1);
        await(caio.customerId(), "PIX_SPLIT_REQUESTED", 1);
        assertThat(notifications(bia.customerId(), "PIX_SPLIT_REQUESTED")).singleElement().satisfies(n -> {
            assertThat(n.title()).isEqualTo("Cliente dividiu \"Churrasco\" com você");
            assertThat(n.message()).isEqualTo("Sua parte é R$ 30,00 (vale até " + until + "). Pague pelo app, em Divisões.");
            assertThat(n.referenceId()).isEqualTo(split.id());
        });
        assertThat(notifications(o.customerId(), "PIX_SPLIT_REQUESTED")).isEmpty();

        // e ela vê a sua parte, com o copia e cola
        assertThat(pixSplits.requestsOf(bia.accountId())).singleElement().satisfies(r -> {
            assertThat(r.splitId()).isEqualTo(split.id());
            assertThat(r.position()).isEqualTo(1);
            assertThat(r.organizerName()).isEqualTo("Cliente");
            assertThat(r.description()).isEqualTo("Churrasco");
            assertThat(r.amount()).isEqualByComparingTo("30.00");
            assertThat(r.status()).isEqualTo("OPEN");
            assertThat(r.pixCopyPaste()).isEqualTo(split.participants().get(0).pixCopyPaste());
            assertThat(r.expiresAt()).isEqualTo(split.expiresAt());
        });
        // só paga a própria parte
        assertThatThrownBy(() -> pixSplits.codeToPay(split.id(), 1, caio.accountId()))
                .isInstanceOf(NotFoundException.class).hasMessage("Parte não encontrada");
        assertThatThrownBy(() -> pixSplits.codeToPay(split.id(), 3, bia.accountId()))
                .isInstanceOf(NotFoundException.class).hasMessage("Parte não encontrada");

        // paga com um toque: o PIX sai da conta dela pelo código da parte
        UUID tx = pixCopyPaste.pay(bia.accountId(), pixSplits.codeToPay(split.id(), 1, bia.accountId()), null, null)
                .transactionId();
        awaitUntil(() -> pixTransactionRepository.findById(tx)
                .map(t -> t.getStatus() == PixTransactionStatus.COMPLETED).orElse(false), Duration.ofSeconds(15));
        assertThat(pixSplits.requestsOf(bia.accountId())).singleElement().satisfies(r -> {
            assertThat(r.status()).isEqualTo("PAID");
            assertThat(r.paidAt()).isNotNull();
        });
        assertThat(pixSplits.get(split.id()).participants().get(0).status()).isEqualTo("PAID");
        assertThatThrownBy(() -> pixSplits.codeToPay(split.id(), 1, bia.accountId()))
                .isInstanceOf(BusinessRuleException.class).hasMessage("Você já pagou sua parte");

        // o lembrete: o Caio recebe no app; o Davi, só pelo texto que quem organizou manda
        PixSplits.RemindOutput reminders = pixSplits.remind(split.id());
        assertThat(reminders.reminders()).extracting(PixSplits.Reminder::name).containsExactly("Caio", "Davi");
        assertThat(reminders.reminders()).extracting(PixSplits.Reminder::notifiedInApp).containsExactly(true, false);
        await(caio.customerId(), "PIX_SPLIT_REMINDER", 1);
        assertThat(notifications(caio.customerId(), "PIX_SPLIT_REMINDER")).singleElement().satisfies(n -> {
            assertThat(n.title()).isEqualTo("Lembrete de Cliente: \"Churrasco\"");
            assertThat(n.message()).isEqualTo("Falta a sua parte, de R$ 30,00 (vale até " + until + "). Pague pelo app, em Divisões.");
        });
        sleep(Duration.ofMillis(500));
        assertThat(notifications(bia.customerId(), "PIX_SPLIT_REMINDER")).as("ela já pagou").isEmpty();

        // cancelada: a parte do Caio não paga mais
        pixSplits.cancel(split.id());
        assertThatThrownBy(() -> pixSplits.codeToPay(split.id(), 2, caio.accountId()))
                .isInstanceOf(BusinessRuleException.class).hasMessage("A divisão foi cancelada");
        assertThat(pixSplits.requestsOf(caio.accountId())).singleElement()
                .satisfies(r -> assertThat(r.status()).isEqualTo("CANCELLED"));
    }

    @Test
    void recusarAParte_cancelaACobranca_saiDoQueFalta_eQuemOrganizouEAvisado() {
        Organizer o = organizer();
        Contact bia = contact();
        Contact caio = contact();
        PixSplits.SplitView split = pixSplits.create(o.accountId(), o.key(), "Churrasco", new BigDecimal("90"), false, null,
                List.of(new BillSplitPolicy.Participant("Bia", null, bia.key()),
                        new BillSplitPolicy.Participant("Caio", null, caio.key()), p("Davi")));
        UUID caioCharge = split.participants().get(1).chargeId();

        // só quem deve recusa a própria parte; motivo com limite
        assertThatThrownBy(() -> pixSplits.decline(split.id(), 2, bia.accountId(), null))
                .isInstanceOf(NotFoundException.class).hasMessage("Parte não encontrada");
        assertThatThrownBy(() -> pixSplits.decline(split.id(), 3, bia.accountId(), null))
                .isInstanceOf(NotFoundException.class).hasMessage("Parte não encontrada");
        assertThatThrownBy(() -> pixSplits.decline(split.id(), 2, caio.accountId(), "x".repeat(101)))
                .isInstanceOf(ValidationException.class).hasMessage("Motivo com até 100 caracteres");

        PixSplits.Request declined = pixSplits.decline(split.id(), 2, caio.accountId(), "  Não fui   ao churrasco ");
        assertThat(declined.status()).isEqualTo("DECLINED");
        assertThat(declined.declinedAt()).isNotNull();
        assertThat(declined.organizerName()).isEqualTo("Cliente");
        assertThat(pixCharges.get(caioCharge).status()).isEqualTo("CANCELLED"); // o código não paga mais
        assertThatThrownBy(() -> pixSplits.decline(split.id(), 2, caio.accountId(), null))
                .isInstanceOf(BusinessRuleException.class).hasMessage("Você já recusou esta parte");
        assertThatThrownBy(() -> pixSplits.codeToPay(split.id(), 2, caio.accountId()))
                .isInstanceOf(BusinessRuleException.class).hasMessage("Você recusou esta parte");
        assertThat(pixSplits.requestsOf(caio.accountId())).singleElement().satisfies(r -> {
            assertThat(r.status()).isEqualTo("DECLINED");
            assertThat(r.declinedAt()).isEqualTo(declined.declinedAt());
        });

        // quem organizou vê a recusa e o motivo; a parte sai do que falta
        PixSplits.SplitView after = pixSplits.get(split.id());
        assertThat(after.status()).isEqualTo("OPEN");
        assertThat(after.pending()).isEqualByComparingTo("60.00");
        assertThat(after.participants().get(1)).satisfies(part -> {
            assertThat(part.status()).isEqualTo("DECLINED");
            assertThat(part.declineReason()).isEqualTo("Não fui ao churrasco");
            assertThat(part.declinedAt()).isEqualTo(declined.declinedAt());
        });
        await(o.customerId(), "PIX_SPLIT_DECLINED", 1);
        assertThat(notifications(o.customerId(), "PIX_SPLIT_DECLINED")).singleElement().satisfies(n -> {
            assertThat(n.title()).isEqualTo("Caio recusou a parte de \"Churrasco\"");
            assertThat(n.message()).isEqualTo("A parte de R$ 30,00 foi cancelada e não conta mais no que falta. "
                    + "Motivo: \"Não fui ao churrasco\". Ainda falta receber R$ 60,00 das outras partes.");
            assertThat(n.referenceId()).isEqualTo(split.id());
        });
        // o lembrete não vai para quem recusou
        assertThat(pixSplits.remind(split.id()).reminders()).extracting(PixSplits.Reminder::name).containsExactly("Bia", "Davi");

        // os outros pagam: quitada, e o aviso conta só quem pagou
        pixCopyPaste.pay(bia.accountId(), pixSplits.codeToPay(split.id(), 1, bia.accountId()), null, null);
        pay(split.participants().get(2).pixCopyPaste());
        await(o.customerId(), "PIX_SPLIT_COMPLETED", 1);
        assertThat(notifications(o.customerId(), "PIX_SPLIT_COMPLETED")).singleElement().satisfies(n ->
                assertThat(n.message()).isEqualTo("As 2 pessoas pagaram suas partes de \"Churrasco\": R$ 60,00 recebidos."));
        PixSplits.SplitView done = pixSplits.get(split.id());
        assertThat(done.status()).isEqualTo("COMPLETED");
        assertThat(done.pending()).isEqualByComparingTo("0");
        assertThat(done.received()).isEqualByComparingTo("60.00");
        assertThatThrownBy(() -> pixSplits.decline(split.id(), 1, bia.accountId(), null))
                .isInstanceOf(BusinessRuleException.class).hasMessage("Você já pagou sua parte");
    }

    @Test
    void repassarAParteRecusada_novaParteComNovaCobranca_eONovoContatoRecebeOPedido() {
        Organizer o = organizer();
        Contact bia = contact();
        Contact caio = contact();
        Contact eva = contact();
        PixSplits.SplitView split = pixSplits.create(o.accountId(), o.key(), "Churrasco", new BigDecimal("90"), false, 2,
                List.of(new BillSplitPolicy.Participant("Bia", null, bia.key()),
                        new BillSplitPolicy.Participant("Caio", null, caio.key()), p("Davi")));
        assertThatThrownBy(() -> pixSplits.reassign(split.id(), 2, "Eva", null))
                .isInstanceOf(BusinessRuleException.class).hasMessage("Só dá para repassar uma parte recusada");
        pixSplits.decline(split.id(), 2, caio.accountId(), null);

        // quem já está na divisão (inclusive quem recusou) não recebe a parte
        assertThatThrownBy(() -> pixSplits.reassign(split.id(), 2, null, bia.key()))
                .isInstanceOf(ValidationException.class).hasMessage("A mesma pessoa aparece duas vezes na divisão");
        assertThatThrownBy(() -> pixSplits.reassign(split.id(), 2, null, caio.key()))
                .isInstanceOf(ValidationException.class).hasMessage("A mesma pessoa aparece duas vezes na divisão");
        assertThatThrownBy(() -> pixSplits.reassign(split.id(), 2, null, null))
                .isInstanceOf(ValidationException.class).hasMessage("Informe o nome de cada pessoa");
        assertThatThrownBy(() -> pixSplits.reassign(split.id(), 9, "Eva", null))
                .isInstanceOf(NotFoundException.class).hasMessage("Parte não encontrada");

        PixSplits.SplitView reassigned = pixSplits.reassign(split.id(), 2, null, eva.key());
        assertThat(reassigned.participants()).extracting(PixSplits.PartView::name)
                .containsExactly("Bia", "Caio", "Davi", "Cliente");
        assertThat(reassigned.participants().get(1)).satisfies(part -> {
            assertThat(part.status()).isEqualTo("DECLINED");
            assertThat(part.resolution()).isEqualTo("REASSIGNED");
            assertThat(part.reassignedTo()).isEqualTo(4);
        });
        assertThat(reassigned.participants().get(3)).satisfies(part -> {
            assertThat(part.position()).isEqualTo(4);
            assertThat(part.amount()).isEqualByComparingTo("30.00");
            assertThat(part.status()).isEqualTo("OPEN");
            assertThat(part.kageContact()).isTrue();
            assertThat(part.chargeId()).isNotEqualTo(split.participants().get(1).chargeId());
            assertThat(pixCharges.get(part.chargeId()).expiresAt()).isEqualTo(split.expiresAt()); // vence junto com as outras
        });
        assertThat(reassigned.pending()).isEqualByComparingTo("90.00");
        assertThat(reassigned.participantCount()).isEqualTo(4);
        await(eva.customerId(), "PIX_SPLIT_REQUESTED", 1);
        assertThat(notifications(eva.customerId(), "PIX_SPLIT_REQUESTED")).singleElement()
                .satisfies(n -> assertThat(n.title()).isEqualTo("Cliente dividiu \"Churrasco\" com você"));
        assertThat(pixSplits.requestsOf(eva.accountId())).singleElement()
                .satisfies(r -> { assertThat(r.position()).isEqualTo(4); assertThat(r.status()).isEqualTo("OPEN"); });

        assertThatThrownBy(() -> pixSplits.reassign(split.id(), 2, "Fabi", null))
                .isInstanceOf(BusinessRuleException.class).hasMessage("A parte já foi repassada");
        assertThatThrownBy(() -> pixSplits.absorb(split.id(), 2))
                .isInstanceOf(BusinessRuleException.class).hasMessage("A parte já foi repassada");

        // todos pagam: quitada, com os 90
        pixCopyPaste.pay(bia.accountId(), pixSplits.codeToPay(split.id(), 1, bia.accountId()), null, null);
        pay(split.participants().get(2).pixCopyPaste());
        pixCopyPaste.pay(eva.accountId(), pixSplits.codeToPay(split.id(), 4, eva.accountId()), null, null);
        await(o.customerId(), "PIX_SPLIT_COMPLETED", 1);
        assertThat(notifications(o.customerId(), "PIX_SPLIT_COMPLETED")).singleElement().satisfies(n ->
                assertThat(n.message()).isEqualTo("As 3 pessoas pagaram suas partes de \"Churrasco\": R$ 90,00 recebidos."));
        assertThat(pixSplits.get(split.id()).status()).isEqualTo("COMPLETED");
    }

    @Test
    void ficarComAParteRecusada_somaNaParteDeQuemOrganizou() {
        Organizer o = organizer();
        Contact bia = contact();
        PixSplits.SplitView split = pixSplits.create(o.accountId(), o.key(), "Pizza", new BigDecimal("90"), null, null,
                List.of(p("Ana"), new BillSplitPolicy.Participant("Bia", null, bia.key())));
        assertThat(split.ownerAmount()).isEqualByComparingTo("30.00");
        pixSplits.decline(split.id(), 2, bia.accountId(), null);

        PixSplits.SplitView absorbed = pixSplits.absorb(split.id(), 2);
        assertThat(absorbed.ownerAmount()).isEqualByComparingTo("60.00");
        assertThat(absorbed.participants().get(1).resolution()).isEqualTo("ABSORBED");
        assertThat(absorbed.participants().get(1).reassignedTo()).isNull();
        assertThat(absorbed.pending()).isEqualByComparingTo("30.00"); // só a da Ana
        assertThatThrownBy(() -> pixSplits.absorb(split.id(), 2))
                .isInstanceOf(BusinessRuleException.class).hasMessage("Você já ficou com esta parte");
        assertThatThrownBy(() -> pixSplits.reassign(split.id(), 2, "Duda", null))
                .isInstanceOf(BusinessRuleException.class).hasMessage("Você já ficou com esta parte");

        // sem entrar na divisão no começo, passa a ter a parte
        Contact caio = contact();
        PixSplits.SplitView other = pixSplits.create(o.accountId(), o.key(), "Bolo", new BigDecimal("40"), false, null,
                List.of(p("Ana"), new BillSplitPolicy.Participant("Caio", null, caio.key())));
        assertThat(other.ownerAmount()).isNull();
        pixSplits.decline(other.id(), 2, caio.accountId(), null);
        assertThat(pixSplits.absorb(other.id(), 2).ownerAmount()).isEqualByComparingTo("20.00");
    }

    @Test
    void repassarDepoisDeQuitada_reabre_eOTodosPagaramSaiNoFim() {
        Organizer o = organizer();
        Contact bia = contact();
        PixSplits.SplitView split = pixSplits.create(o.accountId(), o.key(), "Pizza", new BigDecimal("60"), false, null,
                List.of(p("Ana"), new BillSplitPolicy.Participant("Bia", null, bia.key())));
        pay(split.participants().get(0).pixCopyPaste());
        pixSplits.decline(split.id(), 2, bia.accountId(), null);
        assertThat(pixSplits.get(split.id()).status()).isEqualTo("COMPLETED");

        PixSplits.SplitView reopened = pixSplits.reassign(split.id(), 2, "  Duda  ", null);
        assertThat(reopened.status()).isEqualTo("OPEN");
        assertThat(reopened.completedAt()).isNull();
        assertThat(reopened.participants().get(2)).satisfies(part -> {
            assertThat(part.name()).isEqualTo("Duda");
            assertThat(part.kageContact()).isFalse();
        });
        assertThat(pixCharges.get(reopened.participants().get(2).chargeId()).expiresAt()).isNull(); // a divisão não vence

        pay(reopened.participants().get(2).pixCopyPaste());
        await(o.customerId(), "PIX_SPLIT_COMPLETED", 1);
        assertThat(notifications(o.customerId(), "PIX_SPLIT_COMPLETED")).singleElement().satisfies(n ->
                assertThat(n.message()).isEqualTo("As 2 pessoas pagaram suas partes de \"Pizza\": R$ 60,00 recebidos."));
        assertThat(pixSplits.get(split.id()).completedAt()).isNotNull();
    }

    @Test
    void repassar_divisaoQueVenceHoje_naoDa() {
        Organizer o = organizer();
        Contact bia = contact();
        PixSplits.SplitView split = pixSplits.create(o.accountId(), o.key(), "Pizza", new BigDecimal("60"), false, 1,
                List.of(p("Ana"), new BillSplitPolicy.Participant("Bia", null, bia.key())));
        pixSplits.decline(split.id(), 2, bia.accountId(), null);
        java.time.ZoneId zone = java.time.ZoneId.systemDefault();
        com.kage.shared.domain.DomainTime.use(java.time.Clock.fixed(split.expiresAt().toLocalDate().atTime(12, 0)
                .atZone(zone).toInstant(), zone));
        try {
            assertThatThrownBy(() -> pixSplits.reassign(split.id(), 2, "Duda", null))
                    .isInstanceOf(BusinessRuleException.class)
                    .hasMessage("A divisão vence hoje: fique com a parte ou cobre por fora");
            assertThat(pixSplits.absorb(split.id(), 2).ownerAmount()).isEqualByComparingTo("30.00"); // ficar com ela dá
        } finally {
            com.kage.shared.domain.DomainTime.reset();
        }
    }

    @Test
    void recusarAUltimaQueFaltava_quitaADivisao() {
        Organizer o = organizer();
        Contact bia = contact();
        PixSplits.SplitView split = pixSplits.create(o.accountId(), o.key(), "Pizza", new BigDecimal("60"), false, null,
                List.of(p("Ana"), new BillSplitPolicy.Participant("Bia", null, bia.key())));
        pay(split.participants().get(0).pixCopyPaste());

        pixSplits.decline(split.id(), 2, bia.accountId(), null);
        PixSplits.SplitView done = pixSplits.get(split.id());
        assertThat(done.status()).isEqualTo("COMPLETED");
        assertThat(done.completedAt()).isNotNull();
        await(o.customerId(), "PIX_SPLIT_DECLINED", 1);
        assertThat(notifications(o.customerId(), "PIX_SPLIT_DECLINED")).singleElement().satisfies(n ->
                assertThat(n.message()).isEqualTo("A parte de R$ 30,00 foi cancelada e não conta mais no que falta. "
                        + "Não falta mais ninguém pagar."));
        assertThatThrownBy(() -> pixSplits.cancel(split.id()))
                .isInstanceOf(BusinessRuleException.class).hasMessage("Todos já pagaram sua parte");
    }

    @Test
    void recusarParteDeDivisaoCancelada_naoDa() {
        Organizer o = organizer();
        Contact bia = contact();
        PixSplits.SplitView split = pixSplits.create(o.accountId(), o.key(), "Pizza", new BigDecimal("60"), false, null,
                List.of(p("Ana"), new BillSplitPolicy.Participant("Bia", null, bia.key())));
        pixSplits.cancel(split.id());
        assertThatThrownBy(() -> pixSplits.decline(split.id(), 2, bia.accountId(), null))
                .isInstanceOf(BusinessRuleException.class).hasMessage("A divisão foi cancelada");
        assertThatThrownBy(() -> pixSplits.decline(UUID.randomUUID(), 2, bia.accountId(), null))
                .isInstanceOf(NotFoundException.class).hasMessage("Divisão não encontrada");
    }

    @Test
    void contatoKage_chaveDeForaSuaOuRepetida_naoCriaNada() {
        Organizer o = organizer();
        Contact bia = contact();
        String unknown = "ninguem-" + UUID.randomUUID();
        assertThatThrownBy(() -> pixSplits.create(o.accountId(), o.key(), "Pizza", new BigDecimal("60"), null, null,
                List.of(new BillSplitPolicy.Participant("Zé", null, unknown))))
                .isInstanceOf(BusinessRuleException.class).hasMessage("A chave PIX " + unknown + " não é de um cliente Kage");
        assertThatThrownBy(() -> pixSplits.create(o.accountId(), o.key(), "Pizza", new BigDecimal("60"), null, null,
                List.of(new BillSplitPolicy.Participant("Eu", null, o.key()))))
                .isInstanceOf(BusinessRuleException.class)
                .hasMessage("A chave PIX " + o.key() + " é sua: para entrar na divisão, use includeMe");
        assertThatThrownBy(() -> pixSplits.create(o.accountId(), o.key(), "Pizza", new BigDecimal("60"), null, null,
                List.of(new BillSplitPolicy.Participant("Bia", null, bia.key()),
                        new BillSplitPolicy.Participant("Beatriz", null, bia.key()))))
                .isInstanceOf(ValidationException.class).hasMessage("A mesma pessoa aparece duas vezes na divisão");
        assertThat(pixSplits.list(o.accountId())).isEmpty();
        assertThat(pixSplits.requestsOf(bia.accountId())).isEmpty();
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
    void lembrarQuemNaoPagou_textoProntoComOCodigo_soDasPartesEmAberto() {
        Organizer o = organizer();
        PixSplits.SplitView split = pixSplits.create(o.accountId(), o.key(), "Pizza de sexta", new BigDecimal("100"), null,
                3, List.of(p("Ana"), p("Bruno")));
        pay(split.participants().get(0).pixCopyPaste());

        PixSplits.RemindOutput out = pixSplits.remind(split.id());
        assertThat(out.description()).isEqualTo("Pizza de sexta");
        String until = split.expiresAt().format(java.time.format.DateTimeFormatter.ofPattern("dd/MM"));
        String bruno = split.participants().get(1).pixCopyPaste();
        assertThat(out.reminders()).singleElement().satisfies(r -> {
            assertThat(r.name()).isEqualTo("Bruno");
            assertThat(r.amount()).isEqualByComparingTo("33.33");
            assertThat(r.pixCopyPaste()).isEqualTo(bruno);
            assertThat(r.text()).isEqualTo("Oi, Bruno! Falta a sua parte de \"Pizza de sexta\": R$ 33,33 (vale até " + until
                    + "). É só pagar com este PIX copia e cola:\n" + bruno);
        });
        PixSplits.SplitView after = pixSplits.get(split.id());
        assertThat(after.participants().get(0).lastRemindedAt()).as("a Ana já pagou").isNull();
        assertThat(after.participants().get(1).lastRemindedAt()).isEqualTo(out.remindedAt());

        pay(bruno);
        assertThatThrownBy(() -> pixSplits.remind(split.id())).isInstanceOf(BusinessRuleException.class)
                .hasMessage("Todos já pagaram sua parte");

        PixSplits.SplitView other = pixSplits.create(o.accountId(), o.key(), "Cinema", new BigDecimal("40"), false, null,
                List.of(p("Caio")));
        assertThat(pixSplits.remind(other.id()).reminders().get(0).text())
                .startsWith("Oi, Caio! Falta a sua parte de \"Cinema\": R$ 40,00. É só pagar"); // sem validade
        pixSplits.cancel(other.id());
        assertThatThrownBy(() -> pixSplits.remind(other.id())).isInstanceOf(BusinessRuleException.class)
                .hasMessage("A divisão foi cancelada");
    }

    @Test
    void vencendoAmanha_avisaQuemOrganizou_umaVez_comQuemFalta() {
        Organizer o = organizer();
        PixSplits.SplitView split = pixSplits.create(o.accountId(), o.key(), "Churrasco", new BigDecimal("300"), false, 2,
                List.of(new BillSplitPolicy.Participant("Ana", new BigDecimal("120")), p("Bruno"), p("Caio")));
        PixSplits.SplitView cancelled = pixSplits.create(o.accountId(), o.key(), "Cancelada", new BigDecimal("50"), false, 1,
                List.of(p("Dani")));
        pixSplits.cancel(cancelled.id());
        pay(split.participants().get(0).pixCopyPaste());
        java.time.LocalDate today = com.kage.shared.domain.DomainTime.today();

        pixSplits.runExpiryReminders(today); // vence depois de amanhã: ainda não
        sleep(Duration.ofMillis(500));
        assertThat(notifications(o.customerId(), "PIX_SPLIT_EXPIRING")).isEmpty();

        pixSplits.runExpiryReminders(today.plusDays(1)); // vence amanhã
        awaitUntil(() -> !notifications(o.customerId(), "PIX_SPLIT_EXPIRING").isEmpty(), Duration.ofSeconds(15));
        pixSplits.runExpiryReminders(today.plusDays(2)); // e hoje: já avisou
        sleep(Duration.ofMillis(500));
        assertThat(notifications(o.customerId(), "PIX_SPLIT_EXPIRING")).singleElement().satisfies(n -> {
            assertThat(n.title()).isEqualTo("Divisão vence amanhã: Churrasco");
            assertThat(n.message()).isEqualTo("Ainda faltam Bruno e Caio (R$ 180,00). Mande o lembrete pelo app antes que "
                    + "os códigos vençam.");
        });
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
