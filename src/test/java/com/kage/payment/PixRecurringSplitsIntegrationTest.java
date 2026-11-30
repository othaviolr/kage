package com.kage.payment;

import com.kage.AbstractIntegrationTest;
import com.kage.account.application.usecase.DepositAccount;
import com.kage.notification.application.usecase.ListNotifications;
import com.kage.payment.application.usecase.DeletePixKey;
import com.kage.payment.application.usecase.PixCopyPaste;
import com.kage.payment.application.usecase.PixRecurringSplits;
import com.kage.payment.application.usecase.PixSplits;
import com.kage.payment.application.usecase.RegisterPixKey;
import com.kage.payment.domain.enums.PixKeyType;
import com.kage.payment.domain.enums.PixTransactionStatus;
import com.kage.payment.domain.repository.PixTransactionRepository;
import com.kage.payment.domain.service.BillSplitPolicy;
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
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Divisão recorrente com Postgres e RabbitMQ reais: a divisão sai no dia de cada mês, quem é cliente Kage
 * recebe o pedido, o histórico mostra quem pagou, e o mês que não dá para gerar avisa com o motivo.
 */
class PixRecurringSplitsIntegrationTest extends AbstractIntegrationTest {

    private static final String CREATED = "PIX_RECURRING_SPLIT_CREATED";
    private static final String FAILED = "PIX_RECURRING_SPLIT_FAILED";

    @Autowired PixRecurringSplits recurringSplits;
    @Autowired PixSplits pixSplits;
    @Autowired PixCopyPaste pixCopyPaste;
    @Autowired RegisterPixKey registerPixKey;
    @Autowired DeletePixKey deletePixKey;
    @Autowired DepositAccount depositAccount;
    @Autowired PixTransactionRepository pixTransactionRepository;
    @Autowired ListNotifications listNotifications;

    @AfterEach
    void resetClock() {
        DomainTime.reset();
    }

    private static void today(LocalDate date) {
        ZoneId zone = ZoneId.systemDefault();
        DomainTime.use(Clock.fixed(date.atTime(10, 0).atZone(zone).toInstant(), zone));
    }

    private record Person(UUID customerId, UUID accountId, String key, UUID keyId) {}

    private Person person(String prefix) {
        UUID customerId = newActiveCustomerId();
        UUID accountId = newAccountIdFor(customerId);
        depositAccount.execute(new DepositAccount.Input(accountId, new BigDecimal("1000.00")));
        String key = prefix + "-" + UUID.randomUUID();
        UUID keyId = registerPixKey.execute(new RegisterPixKey.Input(accountId, PixKeyType.RANDOM, key)).pixKeyId();
        return new Person(customerId, accountId, key, keyId);
    }

    private List<ListNotifications.Item> notifications(UUID customerId, String type) {
        return listNotifications.execute(new ListNotifications.Input(customerId, false)).notifications().stream()
                .filter(n -> n.type().equals(type)).toList();
    }

    private void await(UUID customerId, String type, int count) {
        awaitUntil(() -> notifications(customerId, type).size() >= count, Duration.ofSeconds(15));
    }

    private static LocalDate d(int month, int day) {
        return LocalDate.of(2027, month, day);
    }

    @Test
    void saiTodoMesNoDia_comOHistoricoDeQuemPagou_eParar() {
        today(d(1, 5));
        Person organizer = person("aluguel");
        Person bia = person("bia");
        PixRecurringSplits.RecurringView created = recurringSplits.create(organizer.accountId(), organizer.key(),
                "  Aluguel   da república ", new BigDecimal("900.00"), true, 5, null,
                List.of(new BillSplitPolicy.Participant(null, null, bia.key()),
                        new BillSplitPolicy.Participant("Davi", null)));

        // hoje é o dia: a de janeiro já sai
        assertThat(created.description()).isEqualTo("Aluguel da república");
        assertThat(created.status()).isEqualTo("ACTIVE");
        assertThat(created.dayOfMonth()).isEqualTo(5);
        assertThat(created.validForDays()).isEqualTo(10);
        assertThat(created.includeMe()).isTrue();
        assertThat(created.nextRunOn()).isEqualTo(d(2, 5));
        assertThat(created.participants()).extracting(PixRecurringSplits.ParticipantView::name)
                .containsExactly(null, "Davi");
        assertThat(created.months()).singleElement().satisfies(m -> {
            assertThat(m.period()).isEqualTo("2027-01");
            assertThat(m.status()).isEqualTo("OPEN");
            assertThat(m.participantCount()).isEqualTo(2);
            assertThat(m.pending()).isEqualByComparingTo("600.00");
            assertThat(m.participants()).extracting(PixRecurringSplits.MonthPart::name).containsExactly("Cliente", "Davi");
        });
        UUID january = created.months().get(0).splitId();
        PixSplits.SplitView split = pixSplits.get(january);
        assertThat(split.description()).isEqualTo("Aluguel da república 01/2027");
        assertThat(split.ownerAmount()).isEqualByComparingTo("300.00");
        assertThat(split.expiresAt()).isEqualTo(LocalDateTime.of(2027, 1, 15, 23, 59, 59));

        // quem organizou é avisado; a Bia recebe o pedido no app
        await(organizer.customerId(), CREATED, 1);
        assertThat(notifications(organizer.customerId(), CREATED)).singleElement().satisfies(n -> {
            assertThat(n.title()).isEqualTo("Divisão do mês: Aluguel da república 01/2027");
            assertThat(n.message()).isEqualTo("Saíram as cobranças de Cliente e Davi: R$ 600,00 no total. Quem é cliente "
                    + "Kage recebeu o pedido no app; mande o código aos outros pelo app.");
            assertThat(n.referenceId()).isEqualTo(january);
        });
        await(bia.customerId(), "PIX_SPLIT_REQUESTED", 1);

        // a Bia paga: o histórico mostra
        UUID tx = pixCopyPaste.pay(bia.accountId(), pixSplits.codeToPay(january, 1, bia.accountId()), null, null)
                .transactionId();
        awaitUntil(() -> pixTransactionRepository.findById(tx)
                .map(t -> t.getStatus() == PixTransactionStatus.COMPLETED).orElse(false), Duration.ofSeconds(15));
        assertThat(recurringSplits.get(created.id()).months().get(0)).satisfies(m -> {
            assertThat(m.paidCount()).isEqualTo(1);
            assertThat(m.received()).isEqualByComparingTo("300.00");
            assertThat(m.participants()).extracting(PixRecurringSplits.MonthPart::status).containsExactly("PAID", "OPEN");
            assertThat(m.participants().get(0).paidAt()).isNotNull();
        });

        // véspera: nada; no dia, a de fevereiro (cobranças novas)
        // (os testes dividem o banco: a rodada vale para todos, então confere pelo histórico desta)
        recurringSplits.runDue(d(2, 4));
        assertThat(recurringSplits.get(created.id()).months()).hasSize(1);
        today(d(2, 5));
        recurringSplits.runDue(d(2, 5));
        recurringSplits.runDue(d(2, 5)); // de novo no mesmo dia: nada
        PixRecurringSplits.RecurringView feb = recurringSplits.get(created.id());
        assertThat(feb.months()).extracting(PixRecurringSplits.Month::period).containsExactly("2027-02", "2027-01");
        assertThat(feb.months().get(0).participants()).extracting(PixRecurringSplits.MonthPart::status)
                .containsExactly("OPEN", "OPEN");
        assertThat(feb.months().get(0).splitId()).isNotEqualTo(january);
        assertThat(feb.nextRunOn()).isEqualTo(d(3, 5));
        await(organizer.customerId(), CREATED, 2);
        await(bia.customerId(), "PIX_SPLIT_REQUESTED", 2);

        // a rodada do dia 5 não rodou: no dia 7, sai a de março (e a próxima continua no dia 5)
        today(d(3, 7));
        recurringSplits.runDue(d(3, 7));
        PixRecurringSplits.RecurringView march = recurringSplits.get(created.id());
        assertThat(march.months().get(0).period()).isEqualTo("2027-03");
        assertThat(pixSplits.get(march.months().get(0).splitId()).description()).isEqualTo("Aluguel da república 03/2027");
        assertThat(march.nextRunOn()).isEqualTo(d(4, 5));
        assertThat(recurringSplits.list(organizer.accountId())).extracting(PixRecurringSplits.RecurringView::id)
                .containsExactly(created.id());

        // parar: não gera mais, e as já geradas continuam
        PixRecurringSplits.RecurringView stopped = recurringSplits.stop(created.id());
        assertThat(stopped.status()).isEqualTo("STOPPED");
        assertThat(stopped.nextRunOn()).isNull();
        assertThat(stopped.stoppedAt()).isNotNull();
        assertThat(stopped.months()).hasSize(3);
        assertThat(pixSplits.get(march.months().get(0).splitId()).status()).isEqualTo("OPEN"); // a de março segue valendo
        assertThatThrownBy(() -> recurringSplits.stop(created.id()))
                .isInstanceOf(BusinessRuleException.class).hasMessage("A divisão recorrente já foi parada");
        today(d(4, 5));
        recurringSplits.runDue(d(4, 5));
        assertThat(recurringSplits.get(created.id()).months()).hasSize(3);
    }

    @Test
    void mesQueNaoDa_ficaRegistrado_avisa_eOSeguinteTentaDeNovo() {
        today(d(1, 5));
        Person organizer = person("internet");
        // dia 10: hoje não sai nada
        PixRecurringSplits.RecurringView created = recurringSplits.create(organizer.accountId(), organizer.key(),
                "Internet", new BigDecimal("120"), false, 10, 5,
                List.of(new BillSplitPolicy.Participant("Ana", null), new BillSplitPolicy.Participant("Bruno", null)));
        assertThat(created.months()).isEmpty();
        assertThat(created.nextRunOn()).isEqualTo(d(1, 10));
        assertThat(created.includeMe()).isFalse();

        // a chave que recebe foi apagada: o mês não sai
        deletePixKey.execute(organizer.keyId());
        today(d(1, 10));
        assertThat(recurringSplits.runDue(d(1, 10)).failed()).isPositive();
        PixRecurringSplits.RecurringView after = recurringSplits.get(created.id());
        assertThat(after.months()).singleElement().satisfies(m -> {
            assertThat(m.period()).isEqualTo("2027-01");
            assertThat(m.status()).isEqualTo("FAILED");
            assertThat(m.failure()).isEqualTo("A chave PIX não está ativa");
            assertThat(m.splitId()).isNull();
        });
        assertThat(after.nextRunOn()).isEqualTo(d(2, 10));
        assertThat(pixSplits.list(organizer.accountId())).isEmpty(); // nada ficou pela metade
        await(organizer.customerId(), FAILED, 1);
        assertThat(notifications(organizer.customerId(), FAILED)).singleElement().satisfies(n -> {
            assertThat(n.title()).isEqualTo("Divisão do mês não saiu: Internet");
            assertThat(n.message()).isEqualTo("Não deu para gerar a divisão de 01/2027: a chave PIX não está ativa. Crie a "
                    + "deste mês pelo app; a próxima sai em 10/02/2027.");
        });
        recurringSplits.runDue(d(1, 10)); // não insiste no mesmo dia
        assertThat(recurringSplits.get(created.id()).months()).hasSize(1);

        // quem organizou cadastra outra chave e troca na recorrente: fevereiro sai
        String newKey = "internet-nova-" + UUID.randomUUID();
        registerPixKey.execute(new RegisterPixKey.Input(organizer.accountId(), PixKeyType.RANDOM, newKey));
        assertThat(recurringSplits.update(created.id(), new PixRecurringSplits.Changes(newKey, null, null, null, null,
                null, null)).pixKey()).isEqualTo(newKey);
        today(d(2, 10));
        recurringSplits.runDue(d(2, 10));
        assertThat(recurringSplits.get(created.id()).months()).extracting(PixRecurringSplits.Month::status)
                .containsExactly("OPEN", "FAILED");
    }

    @Test
    void editar_valeAPartirDaProximaDivisao_semMexerNasGeradas() {
        today(d(1, 5));
        Person organizer = person("rep");
        Person bia = person("bia");
        Person caio = person("caio");
        PixRecurringSplits.RecurringView created = recurringSplits.create(organizer.accountId(), organizer.key(),
                "Aluguel", new BigDecimal("900"), true, 5, null,
                List.of(new BillSplitPolicy.Participant("Bia", null, bia.key()), new BillSplitPolicy.Participant("Davi", null)));
        UUID january = created.months().get(0).splitId();
        assertThat(created.updatedAt()).isNull();

        // o aluguel reajustou, o Davi saiu e o Caio entrou
        today(d(1, 20));
        PixRecurringSplits.RecurringView edited = recurringSplits.update(created.id(), new PixRecurringSplits.Changes(
                null, null, new BigDecimal("960"), null, null, null,
                List.of(new BillSplitPolicy.Participant("Bia", null, bia.key()),
                        new BillSplitPolicy.Participant("Caio", null, caio.key()))));
        assertThat(edited.total()).isEqualByComparingTo("960");
        assertThat(edited.participants()).extracting(PixRecurringSplits.ParticipantView::pixKey)
                .containsExactly(bia.key(), caio.key());
        assertThat(edited.updatedAt()).isNotNull();
        assertThat(edited.nextRunOn()).isEqualTo(d(2, 5)); // o dia não mudou
        // janeiro continua como saiu
        assertThat(edited.months()).singleElement().satisfies(m -> {
            assertThat(m.splitId()).isEqualTo(january);
            assertThat(m.participants()).extracting(PixRecurringSplits.MonthPart::name).containsExactly("Bia", "Davi");
            assertThat(m.pending()).isEqualByComparingTo("600.00");
        });

        // fevereiro já sai com o valor e as pessoas novas
        today(d(2, 5));
        recurringSplits.runDue(d(2, 5));
        PixRecurringSplits.Month feb = recurringSplits.get(created.id()).months().get(0);
        assertThat(feb.participants()).extracting(PixRecurringSplits.MonthPart::amount)
                .usingElementComparator(BigDecimal::compareTo).containsExactly(new BigDecimal("320"), new BigDecimal("320"));
        assertThat(pixSplits.get(feb.splitId()).ownerAmount()).isEqualByComparingTo("320.00");
        await(caio.customerId(), "PIX_SPLIT_REQUESTED", 1);

        // trocar o dia: fevereiro já teve divisão, então a próxima é no novo dia de março
        today(d(2, 10));
        assertThat(recurringSplits.update(created.id(), new PixRecurringSplits.Changes(null, null, null, null, 20, null,
                null)).nextRunOn()).isEqualTo(d(3, 20));
        // no dia 1º de março, trocar para o dia 1: março ainda não teve, sai na hora
        today(d(3, 1));
        PixRecurringSplits.RecurringView now = recurringSplits.update(created.id(), new PixRecurringSplits.Changes(
                null, "Aluguel da casa", null, false, 1, 7, null));
        assertThat(now.months()).extracting(PixRecurringSplits.Month::period).containsExactly("2027-03", "2027-02", "2027-01");
        assertThat(now.nextRunOn()).isEqualTo(d(4, 1));
        PixSplits.SplitView march = pixSplits.get(now.months().get(0).splitId());
        assertThat(march.description()).isEqualTo("Aluguel da casa 03/2027");
        assertThat(march.ownerAmount()).isNull(); // includeMe = false: 480 para cada
        assertThat(march.pending()).isEqualByComparingTo("960.00");
        assertThat(march.expiresAt()).isEqualTo(LocalDateTime.of(2027, 3, 8, 23, 59, 59));

        // conferida como na criação; nada muda se não passa
        UUID id = created.id();
        assertThatThrownBy(() -> recurringSplits.update(id, new PixRecurringSplits.Changes(null, null, null, null, null,
                null, null))).isInstanceOf(ValidationException.class).hasMessage("Informe o que mudar na divisão recorrente");
        assertThatThrownBy(() -> recurringSplits.update(id, new PixRecurringSplits.Changes(null, null, null, null, 29,
                null, null))).isInstanceOf(ValidationException.class).hasMessage("Dia do mês de 1 a 28");
        assertThatThrownBy(() -> recurringSplits.update(id, new PixRecurringSplits.Changes(null, null, null, null, null,
                null, List.of()))).isInstanceOf(ValidationException.class).hasMessage("Informe quem vai dividir a conta");
        assertThatThrownBy(() -> recurringSplits.update(id, new PixRecurringSplits.Changes(null, null, null, null, null,
                null, List.of(new BillSplitPolicy.Participant("Ana", null, "nao-e-kage")))))
                .isInstanceOf(BusinessRuleException.class).hasMessage("A chave PIX nao-e-kage não é de um cliente Kage");
        assertThat(recurringSplits.get(id).participants()).hasSize(2);

        recurringSplits.stop(id);
        assertThatThrownBy(() -> recurringSplits.update(id, new PixRecurringSplits.Changes(null, null,
                new BigDecimal("1000"), null, null, null, null)))
                .isInstanceOf(BusinessRuleException.class).hasMessage("A divisão recorrente foi parada");
        assertThatThrownBy(() -> recurringSplits.update(UUID.randomUUID(), new PixRecurringSplits.Changes(null, null,
                new BigDecimal("1000"), null, null, null, null)))
                .isInstanceOf(NotFoundException.class).hasMessage("Divisão recorrente não encontrada");
    }

    @Test
    void conferidaNaCriacao() {
        today(d(1, 12));
        Person organizer = person("valida");
        List<BillSplitPolicy.Participant> two = List.of(new BillSplitPolicy.Participant("Ana", null),
                new BillSplitPolicy.Participant("Bruno", null));
        UUID account = organizer.accountId();
        String key = organizer.key();
        BigDecimal total = new BigDecimal("100");
        assertThatThrownBy(() -> recurringSplits.create(account, key, " ", total, null, 5, null, two))
                .isInstanceOf(ValidationException.class).hasMessage("Informe o que está sendo dividido");
        assertThatThrownBy(() -> recurringSplits.create(account, key, "x".repeat(33), total, null, 5, null, two))
                .isInstanceOf(ValidationException.class).hasMessage("Descrição com até 32 caracteres");
        assertThatThrownBy(() -> recurringSplits.create(account, key, "Luz", total, null, null, null, two))
                .isInstanceOf(ValidationException.class).hasMessage("Informe o dia do mês da divisão (dayOfMonth)");
        assertThatThrownBy(() -> recurringSplits.create(account, key, "Luz", total, null, 29, null, two))
                .isInstanceOf(ValidationException.class).hasMessage("Dia do mês de 1 a 28");
        assertThatThrownBy(() -> recurringSplits.create(account, key, "Luz", total, null, 5, 29, two))
                .isInstanceOf(ValidationException.class).hasMessage("Validade de 1 a 28 dias");
        assertThatThrownBy(() -> recurringSplits.create(account, key, "Luz", total, null, 5, null, List.of()))
                .isInstanceOf(ValidationException.class).hasMessage("Informe quem vai dividir a conta");
        assertThatThrownBy(() -> recurringSplits.create(account, "chave-de-outro", "Luz", total, null, 5, null, two))
                .isInstanceOf(NotFoundException.class).hasMessage("Chave PIX não encontrada nesta conta");
        assertThatThrownBy(() -> recurringSplits.create(account, key, "Luz", total, null, 5, null,
                List.of(new BillSplitPolicy.Participant("Ana", null, "chave-que-nao-existe"))))
                .isInstanceOf(BusinessRuleException.class).hasMessage("A chave PIX chave-que-nao-existe não é de um cliente Kage");
        assertThat(recurringSplits.list(account)).isEmpty();

        // dia 5, criada no dia 12: a primeira sai em fevereiro
        PixRecurringSplits.RecurringView ok = recurringSplits.create(account, key, "Luz", total, null, 5, null, two);
        assertThat(ok.nextRunOn()).isEqualTo(d(2, 5));
        assertThat(ok.months()).isEmpty();
        assertThatThrownBy(() -> recurringSplits.get(UUID.randomUUID()))
                .isInstanceOf(NotFoundException.class).hasMessage("Divisão recorrente não encontrada");
    }
}
