package com.kage.payment.application.usecase;

import com.kage.payment.domain.repository.PixRecurringSplitRepository;
import com.kage.payment.domain.repository.PixRecurringSplitRepository.Participant;
import com.kage.payment.domain.repository.PixRecurringSplitRepository.Recurring;
import com.kage.payment.domain.service.BillSplitPolicy;
import com.kage.shared.domain.DomainTime;
import com.kage.shared.domain.exception.BusinessRuleException;
import com.kage.shared.domain.exception.DomainException;
import com.kage.shared.domain.exception.NotFoundException;
import com.kage.shared.domain.exception.ValidationException;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Divisão recorrente: a conta que se repete todo mês (aluguel, internet da república) com as mesmas
 * pessoas e valores. No dia escolhido, o Kage gera a divisão do mês ({@link PixSplits#create}, descrição
 * "Aluguel 12/2026") com cobranças novas — quem é cliente Kage recebe o pedido no app, e quem organizou
 * recebe o aviso para mandar o código aos demais. O histórico mostra, mês a mês, quem pagou. Se um mês não
 * dá para gerar (a chave que recebe foi apagada, um participante deixou de ser cliente Kage...), quem
 * organizou é avisado com o motivo e o mês seguinte é tentado normalmente. Parar não mexe nas divisões já
 * geradas.
 */
public class PixRecurringSplits {

    private static final org.slf4j.Logger logger = org.slf4j.LoggerFactory.getLogger(PixRecurringSplits.class);

    static final int MAX_DESCRIPTION = 32;
    /** O dia do mês vai até 28: todo mês tem. */
    static final int MAX_DAY = 28;
    /** Validade das cobranças de cada mês: até 28 dias, para não encostar na do mês seguinte. */
    static final int MAX_VALID_DAYS = 28;
    static final int DEFAULT_VALID_DAYS = 10;
    static final int LIST_LIMIT = 50;

    private static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("MM/yyyy");

    /** @param amount nulo = parte igual do que sobra; {@code pixKey} de um cliente Kage, se informada */
    public record ParticipantView(int position, String name, BigDecimal amount, String pixKey) {}

    /** Uma pessoa na divisão de um mês: OPEN, PROCESSING, PAID, EXPIRED, CANCELLED ou DECLINED. */
    public record MonthPart(int position, String name, BigDecimal amount, String status, LocalDateTime paidAt) {}

    /**
     * Um mês da divisão recorrente.
     *
     * @param period  yyyy-MM
     * @param status  o da divisão do mês (OPEN, COMPLETED, EXPIRED, CANCELLED) ou FAILED (não saiu: {@code failure})
     */
    public record Month(String period, UUID splitId, String status, String failure, int participantCount, int paidCount,
                        BigDecimal received, BigDecimal pending, List<MonthPart> participants, LocalDateTime createdAt) {}

    /**
     * @param status    ACTIVE ou STOPPED
     * @param nextRunOn o dia da próxima divisão; nulo se parada
     * @param updatedAt a última edição; nula = nunca foi editada
     * @param months    os meses gerados, do mais recente para o mais antigo
     */
    public record RecurringView(UUID id, UUID accountId, String pixKey, String description, BigDecimal total,
                                boolean includeMe, int dayOfMonth, int validForDays, String status, LocalDate nextRunOn,
                                LocalDateTime createdAt, LocalDateTime updatedAt, LocalDateTime stoppedAt,
                                List<ParticipantView> participants, List<Month> months) {}

    /**
     * O que mudar numa divisão recorrente: cada campo nulo fica como está; {@code participants} troca a lista
     * inteira (as mesmas regras da criação).
     */
    public record Changes(String pixKey, String description, BigDecimal total, Boolean includeMe, Integer dayOfMonth,
                          Integer validForDays, List<BillSplitPolicy.Participant> participants) {

        boolean isEmpty() {
            return pixKey == null && description == null && total == null && includeMe == null && dayOfMonth == null
                    && validForDays == null && participants == null;
        }
    }

    /** O aviso para quem organizou: a divisão do mês saiu. {@code kageContacts} já receberam o pedido no app. */
    public record MonthCreated(UUID recurringId, UUID splitId, UUID accountId, String description, List<String> names,
                               BigDecimal pending, int kageContacts) {}

    /** O aviso para quem organizou: a divisão do mês não saiu. */
    public record MonthFailed(UUID recurringId, UUID accountId, String description, String period, String reason,
                              LocalDate nextRunOn) {}

    /** @param created divisões geradas nesta rodada; {@code failed} meses que não deram */
    public record RunOutput(LocalDate date, int due, int created, int failed) {}

    private final PixRecurringSplitRepository repository;
    private final PixSplits pixSplits;
    private final PixEventPublisher events;
    private final TransactionTemplate transactions;

    public PixRecurringSplits(PixRecurringSplitRepository repository, PixSplits pixSplits, PixEventPublisher events,
                              TransactionTemplate transactions) {
        this.repository = repository;
        this.pixSplits = pixSplits;
        this.events = events;
        this.transactions = transactions;
    }

    /**
     * A divisão sai todo mês no dia {@code dayOfMonth} (1 a 28), a primeira no próximo desses dias — hoje,
     * se for o dia (aí já sai na hora). Tudo é conferido agora como numa divisão comum.
     *
     * @param validForDays validade das cobranças de cada mês (1 a 28; nulo = {@value #DEFAULT_VALID_DAYS})
     */
    @Transactional
    public RecurringView create(UUID accountId, String pixKey, String description, BigDecimal total, Boolean includeMe,
                                Integer dayOfMonth, Integer validForDays, List<BillSplitPolicy.Participant> participants) {
        if (dayOfMonth == null) throw new ValidationException("Informe o dia do mês da divisão (dayOfMonth)");
        String what = checked(accountId, pixKey, description, total, includeMe, dayOfMonth,
                validForDays == null ? DEFAULT_VALID_DAYS : validForDays, participants);
        LocalDate today = DomainTime.today();
        UUID id = UUID.randomUUID();
        LocalDate first = onOrAfter(today, dayOfMonth);
        repository.insert(new Recurring(id, accountId, pixKey.strip(), what, total, includeMe == null || includeMe,
                dayOfMonth, validForDays == null ? DEFAULT_VALID_DAYS : validForDays, first, DomainTime.now(), null),
                numbered(participants));
        if (first.equals(today)) generate(id, today);
        return view(find(id));
    }

    /**
     * Muda a divisão recorrente a partir da próxima divisão gerada (o aluguel reajustou, alguém saiu da
     * república): as já geradas ficam como estão. Tudo é conferido de novo, como na criação. Mudar o dia
     * remarca a próxima para o novo dia — no mês que ainda não teve divisão; se o novo dia é hoje, ela sai na
     * hora.
     */
    @Transactional
    public RecurringView update(UUID id, Changes changes) {
        if (changes == null || changes.isEmpty()) throw new ValidationException("Informe o que mudar na divisão recorrente");
        Recurring r = repository.findByIdForUpdate(id)
                .orElseThrow(() -> new NotFoundException("Divisão recorrente não encontrada"));
        if (r.stoppedAt() != null) throw new BusinessRuleException("A divisão recorrente foi parada");
        String pixKey = changes.pixKey() != null ? changes.pixKey() : r.pixKey();
        BigDecimal total = changes.total() != null ? changes.total() : r.total();
        boolean includeMe = changes.includeMe() != null ? changes.includeMe() : r.includeMe();
        int day = changes.dayOfMonth() != null ? changes.dayOfMonth() : r.dayOfMonth();
        int days = changes.validForDays() != null ? changes.validForDays() : r.validForDays();
        List<BillSplitPolicy.Participant> participants = changes.participants() != null ? changes.participants()
                : repository.participantsOf(id).stream()
                .map(p -> new BillSplitPolicy.Participant(p.name(), p.amount(), p.pixKey())).toList();
        String what = checked(r.accountId(), pixKey, changes.description() != null ? changes.description() : r.description(),
                total, includeMe, day, days, participants);

        LocalDate today = DomainTime.today();
        LocalDate next = r.nextRunOn();
        if (day != r.dayOfMonth()) {
            next = onOrAfter(today, day);
            // o mês que já teve divisão (ou a tentativa) não ganha outra: a próxima vai para o seguinte
            java.util.Set<String> done = new java.util.HashSet<>();
            repository.runsOf(id).forEach(run -> done.add(run.period()));
            if (done.contains(YearMonth.from(next).toString())) next = next.plusMonths(1);
        }
        repository.update(new Recurring(id, r.accountId(), pixKey.strip(), what, total, includeMe, day, days, next,
                r.createdAt(), null, DomainTime.now()));
        if (changes.participants() != null) repository.replaceParticipants(id, numbered(participants));
        if (next.equals(today)) generate(id, today);
        return view(find(id));
    }

    /** Confere a configuração (as regras da divisão comum, com a descrição de um mês) e devolve a descrição limpa. */
    private String checked(UUID accountId, String pixKey, String description, BigDecimal total, Boolean includeMe,
                           int dayOfMonth, int validForDays, List<BillSplitPolicy.Participant> participants) {
        if (description == null || description.isBlank()) throw new ValidationException("Informe o que está sendo dividido");
        String what = description.strip().replaceAll("\\s+", " ");
        if (what.length() > MAX_DESCRIPTION) {
            throw new ValidationException("Descrição com até " + MAX_DESCRIPTION + " caracteres");
        }
        if (dayOfMonth < 1 || dayOfMonth > MAX_DAY) throw new ValidationException("Dia do mês de 1 a " + MAX_DAY);
        if (validForDays < 1 || validForDays > MAX_VALID_DAYS) {
            throw new ValidationException("Validade de 1 a " + MAX_VALID_DAYS + " dias");
        }
        // a descrição de cada mês leva o mês ("Aluguel 12/2026"): confere já com ela
        pixSplits.validate(accountId, pixKey, monthly(what, YearMonth.from(DomainTime.today())), total, includeMe,
                participants);
        return what;
    }

    private static List<Participant> numbered(List<BillSplitPolicy.Participant> participants) {
        List<Participant> people = new ArrayList<>();
        for (int i = 0; i < participants.size(); i++) {
            BillSplitPolicy.Participant p = participants.get(i);
            people.add(new Participant(i + 1, blankToNull(p.name()), p.amount(), blankToNull(p.pixKey())));
        }
        return people;
    }

    public List<RecurringView> list(UUID accountId) {
        return repository.findByAccountId(accountId, LIST_LIMIT).stream().map(this::view).toList();
    }

    public RecurringView get(UUID id) {
        return view(find(id));
    }

    public UUID accountOf(UUID id) {
        return find(id).accountId();
    }

    /** Para de gerar: as divisões já geradas continuam como estão (dá para cancelar cada uma). */
    @Transactional
    public RecurringView stop(UUID id) {
        Recurring recurring = repository.findByIdForUpdate(id)
                .orElseThrow(() -> new NotFoundException("Divisão recorrente não encontrada"));
        if (recurring.stoppedAt() != null) throw new BusinessRuleException("A divisão recorrente já foi parada");
        repository.stop(id, DomainTime.now());
        return view(find(id));
    }

    /**
     * Rodada diária (job ou backoffice): gera a divisão de cada recorrente cujo dia chegou. Um dia sem rodada
     * não perde o mês (gera no dia seguinte, com o mês do dia marcado). Cada uma na própria transação; o mês
     * que não dá para gerar fica registrado com o motivo, e a próxima vai para o mês seguinte.
     */
    public RunOutput runDue(LocalDate today) {
        if (transactions == null) throw new IllegalStateException("Transações não configuradas");
        List<UUID> due = repository.findDue(today);
        int created = 0;
        int failed = 0;
        for (UUID id : due) {
            try {
                if (Boolean.TRUE.equals(transactions.execute(tx -> generate(id, today)))) created++;
            } catch (DomainException e) {
                // a transação da tentativa foi desfeita: o motivo fica registrado numa nova
                try {
                    if (Boolean.TRUE.equals(transactions.execute(tx -> fail(id, today, e.getMessage())))) failed++;
                } catch (RuntimeException again) {
                    logger.warn("Divisão recorrente {} fica para a próxima rodada: {}", id, again.getMessage());
                }
            } catch (RuntimeException e) {
                logger.warn("Divisão recorrente {} fica para a próxima rodada: {}", id, e.getMessage());
            }
        }
        if (!due.isEmpty()) logger.info("Divisões recorrentes de {}: {} geradas, {} não saíram", today, created, failed);
        return new RunOutput(today, due.size(), created, failed);
    }

    private boolean generate(UUID id, LocalDate today) {
        Recurring r = repository.findByIdForUpdate(id).orElseThrow();
        if (r.stoppedAt() != null || r.nextRunOn().isAfter(today)) return false;
        YearMonth period = YearMonth.from(r.nextRunOn());
        List<BillSplitPolicy.Participant> people = repository.participantsOf(id).stream()
                .map(p -> new BillSplitPolicy.Participant(p.name(), p.amount(), p.pixKey())).toList();
        PixSplits.SplitView split = pixSplits.create(r.accountId(), r.pixKey(), monthly(r.description(), period), r.total(),
                r.includeMe(), r.validForDays(), people);
        if (!repository.insertRun(id, period.toString(), split.id(), null, DomainTime.now())) {
            throw new IllegalStateException("O mês " + period + " já foi gerado");
        }
        repository.scheduleNext(id, after(today, r.dayOfMonth()));
        events.publishRecurringSplitCreated(new MonthCreated(id, split.id(), r.accountId(), split.description(),
                split.participants().stream().map(PixSplits.PartView::name).toList(), split.pending(),
                (int) split.participants().stream().filter(PixSplits.PartView::kageContact).count()));
        return true;
    }

    private boolean fail(UUID id, LocalDate today, String reason) {
        Recurring r = repository.findByIdForUpdate(id).orElseThrow();
        if (r.stoppedAt() != null || r.nextRunOn().isAfter(today)) return false;
        String period = YearMonth.from(r.nextRunOn()).toString();
        String why = reason == null || reason.isBlank() ? "erro ao gerar as cobranças"
                : reason.length() > 200 ? reason.substring(0, 200) : reason;
        repository.insertRun(id, period, null, why, DomainTime.now());
        LocalDate next = after(today, r.dayOfMonth());
        repository.scheduleNext(id, next);
        events.publishRecurringSplitFailed(new MonthFailed(id, r.accountId(), r.description(), period, why, next));
        return true;
    }

    /** "Aluguel 12/2026". */
    static String monthly(String description, YearMonth period) {
        return description + " " + period.format(MONTH);
    }

    /** O primeiro dia {@code day} a partir de {@code from} (o próprio, se for ele). */
    static LocalDate onOrAfter(LocalDate from, int day) {
        LocalDate candidate = from.withDayOfMonth(day);
        return candidate.isBefore(from) ? candidate.plusMonths(1) : candidate;
    }

    /** O primeiro dia {@code day} depois de {@code from}. */
    static LocalDate after(LocalDate from, int day) {
        return onOrAfter(from.plusDays(1), day);
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }

    private RecurringView view(Recurring r) {
        List<ParticipantView> people = repository.participantsOf(r.id()).stream()
                .map(p -> new ParticipantView(p.position(), p.name(), p.amount(), p.pixKey())).toList();
        List<Month> months = new ArrayList<>();
        for (PixRecurringSplitRepository.Run run : repository.runsOf(r.id())) {
            if (run.splitId() == null) {
                months.add(new Month(run.period(), null, "FAILED", run.failure(), 0, 0, BigDecimal.ZERO, BigDecimal.ZERO,
                        List.of(), run.createdAt()));
                continue;
            }
            PixSplits.SplitView split = pixSplits.get(run.splitId());
            months.add(new Month(run.period(), split.id(), split.status(), null, split.participantCount(), split.paidCount(),
                    split.received(), split.pending(), split.participants().stream()
                    .map(p -> new MonthPart(p.position(), p.name(), p.amount(), p.status(), p.paidAt())).toList(),
                    run.createdAt()));
        }
        boolean stopped = r.stoppedAt() != null;
        return new RecurringView(r.id(), r.accountId(), r.pixKey(), r.description(), r.total(), r.includeMe(),
                r.dayOfMonth(), r.validForDays(), stopped ? "STOPPED" : "ACTIVE", stopped ? null : r.nextRunOn(),
                r.createdAt(), r.updatedAt(), r.stoppedAt(), people, List.copyOf(months));
    }

    private Recurring find(UUID id) {
        return repository.findById(id).orElseThrow(() -> new NotFoundException("Divisão recorrente não encontrada"));
    }
}
