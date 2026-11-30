package com.kage.payment.application.usecase;

import com.kage.payment.domain.entity.PixKey;
import com.kage.payment.domain.enums.PixKeyStatus;
import com.kage.payment.domain.repository.PixKeyRepository;
import com.kage.payment.domain.repository.PixSplitRepository;
import com.kage.payment.domain.service.AccountHolderDirectory;
import com.kage.payment.domain.repository.PixSplitRepository.Part;
import com.kage.payment.domain.repository.PixSplitRepository.Split;
import com.kage.payment.domain.service.BillSplitPolicy;
import com.kage.shared.domain.DomainTime;
import com.kage.shared.domain.exception.BusinessRuleException;
import com.kage.shared.domain.exception.NotFoundException;
import com.kage.shared.domain.exception.ValidationException;
import com.kage.shared.domain.pix.PixBrCode;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Dividir a conta com PIX: o cliente informa o total, a descrição e quem vai pagar (com valor combinado
 * ou não), e o Kage divide ({@link BillSplitPolicy}) e gera uma cobrança PIX de <b>uso único</b> para cada
 * parte ({@link PixCharges}), com a mensagem "descrição - nome". Cada um paga a sua pelo copia e cola, de
 * qualquer banco. Quem é cliente Kage pode ser informado pela chave PIX: recebe o pedido e os lembretes no
 * app, vê as partes que deve ({@link #requestsOf}) e paga com um toque ({@link #codeToPay}); a divisão mostra quem já pagou, quanto entrou e quanto falta. Quem organizou recebe o
 * "Cobrança paga" de cada parte e, quando a última é paga, o aviso de que todos pagaram.
 */
public class PixSplits {

    static final int LIST_LIMIT = 50;
    static final int MAX_DESCRIPTION = 40;

    /**
     * @param status        OPEN, PROCESSING (o PIX está a caminho), PAID, EXPIRED, CANCELLED ou DECLINED (quem deve
     *                      recusou: não conta no que falta)
     * @param payerName     quem pagou (o PIX concluído); nulo enquanto não pagou
     * @param kageContact   a pessoa foi informada pela chave PIX de um cliente Kage (recebe os avisos no app)
     * @param declineReason o motivo da recusa, se ela deu
     * @param resolution    o destino da parte recusada: REASSIGNED (repassada a outra pessoa, a parte
     *                      {@code reassignedTo}) ou ABSORBED (quem organizou ficou com ela); nulo = nenhum ainda
     */
    public record PartView(int position, String name, BigDecimal amount, UUID chargeId, String pixCopyPaste,
                           String status, String payerName, LocalDateTime paidAt, LocalDateTime lastRemindedAt,
                           boolean kageContact, LocalDateTime declinedAt, String declineReason, String resolution,
                           Integer reassignedTo) {}

    /** Quem deve recusou a parte: o aviso para quem organizou. */
    public record PartDeclined(UUID splitId, int position, UUID accountId, String name, String description,
                               BigDecimal amount, String reason, BigDecimal pending) {}

    static final int MAX_DECLINE_REASON = 100;

    /**
     * O que mandar para quem falta pagar: o texto pronto (com o copia e cola) para colar numa conversa.
     *
     * @param notifiedInApp a pessoa é cliente Kage: o lembrete já chegou no app dela
     */
    public record Reminder(int position, String name, BigDecimal amount, String pixCopyPaste, String text,
                           boolean notifiedInApp) {}

    /**
     * Uma parte que o cliente deve na divisão de outro cliente Kage.
     *
     * @param status OPEN, PROCESSING, PAID, EXPIRED, CANCELLED ou DECLINED (o da parte)
     */
    public record Request(UUID splitId, int position, String organizerName, String description, BigDecimal amount,
                          String status, String pixCopyPaste, LocalDateTime expiresAt, LocalDateTime paidAt,
                          LocalDateTime requestedAt, LocalDateTime declinedAt) {}

    /** O pedido da parte (ou o lembrete, {@code reminder}) para quem deve, cliente Kage. */
    public record PartRequested(UUID splitId, int position, UUID debtorAccountId, String organizerName, String description,
                                BigDecimal amount, LocalDateTime expiresAt, boolean reminder) {}

    public record RemindOutput(UUID splitId, String description, LocalDateTime remindedAt, List<Reminder> reminders) {}

    /**
     * O aviso para quem organizou: a divisão vence hoje ou amanhã e ainda falta gente.
     *
     * @param daysLeft 0 = vence hoje, 1 = amanhã
     * @param missing  quem ainda não pagou, na ordem da divisão; {@code pending} é quanto falta
     */
    public record SplitExpiring(UUID splitId, UUID accountId, String description, LocalDateTime expiresAt, int daysLeft,
                                List<String> missing, BigDecimal pending) {}

    /** @param reminders avisos de vencimento enviados nesta rodada */
    public record RunOutput(java.time.LocalDate date, int splitsChecked, int reminders) {}

    /**
     * @param ownerAmount a parte de quem organizou (não é cobrada); nula se ele não entrou na divisão
     * @param status      OPEN; COMPLETED (todos pagaram); EXPIRED (venceu sem todos pagarem); CANCELLED
     * @param pending     quanto falta: as partes ainda não pagas
     */
    public record SplitView(UUID id, UUID accountId, String pixKey, String description, BigDecimal total,
                            BigDecimal ownerAmount, String status, int participantCount, int paidCount,
                            BigDecimal received, BigDecimal pending, LocalDateTime createdAt, LocalDateTime expiresAt,
                            LocalDateTime cancelledAt, LocalDateTime completedAt, List<PartView> participants) {}

    /** O aviso para quem organizou: todas as partes foram pagas. */
    public record SplitCompleted(UUID splitId, UUID accountId, String description, BigDecimal received,
                                 int participantCount) {}

    private final PixSplitRepository splits;
    private final PixCharges pixCharges;
    private final PixEventPublisher events;
    private final org.springframework.transaction.support.TransactionTemplate transactions;
    private final PixKeyRepository pixKeys;
    private final AccountHolderDirectory holders;

    public PixSplits(PixSplitRepository splits, PixCharges pixCharges, PixEventPublisher events) {
        this(splits, pixCharges, events, null, null, null);
    }

    /**
     * @param transactions a rodada dos avisos de vencimento grava cada divisão na própria transação
     * @param pixKeys      para achar o cliente Kage pela chave PIX do participante
     * @param holders      o nome de quem organizou (nos avisos) e de quem deve (quando falta o nome)
     */
    public PixSplits(PixSplitRepository splits, PixCharges pixCharges, PixEventPublisher events,
                     org.springframework.transaction.support.TransactionTemplate transactions, PixKeyRepository pixKeys,
                     AccountHolderDirectory holders) {
        this.pixKeys = pixKeys;
        this.holders = holders;
        this.transactions = transactions;
        this.splits = splits;
        this.pixCharges = pixCharges;
        this.events = events;
    }

    /**
     * @param includeMe    nulo = sim: quem organizou também consumiu e fica com uma parte (sem cobrança)
     * @param validForDays nulo = sem validade; as cobranças vencem juntas (1 a 365 dias)
     */
    @Transactional
    public SplitView create(UUID accountId, String pixKey, String description, BigDecimal total, Boolean includeMe,
                            Integer validForDays, List<BillSplitPolicy.Participant> participants) {
        Prepared prepared = prepare(accountId, pixKey, description, total, includeMe, participants);
        String what = prepared.description();
        BigDecimal value = prepared.total();
        List<UUID> debtors = prepared.debtors();
        participants = prepared.participants();
        BillSplitPolicy.Split split = prepared.split();
        if (pixKey == null || pixKey.isBlank()) throw new ValidationException("Escolha a chave PIX que vai receber");
        String key = pixKey.strip();

        UUID id = UUID.randomUUID();
        List<Part> parts = new ArrayList<>();
        LocalDateTime expiresAt = null;
        for (int i = 0; i < participants.size(); i++) {
            String name = BillSplitPolicy.name(participants.get(i).name());
            PixCharges.ChargeView charge = pixCharges.create(accountId, key, split.parts().get(i), message(key, what, name),
                    true, validForDays);
            parts.add(new Part(id, i + 1, name, split.parts().get(i), charge.id(), null, debtors.get(i)));
            if (i == 0) expiresAt = charge.expiresAt();
        }
        splits.insert(new Split(id, accountId, key, what, value, split.ownerAmount(), DomainTime.now(), null, null,
                expiresAt, null), parts);
        if (parts.stream().anyMatch(p -> p.debtorAccountId() != null)) {
            String organizer = firstName(accountId);
            for (Part part : parts) {
                if (part.debtorAccountId() == null) continue;
                events.publishSplitPartRequested(new PartRequested(id, part.position(), part.debtorAccountId(), organizer,
                        what, part.amount(), expiresAt, false));
            }
        }
        return view(find(id));
    }

    /** A divisão conferida e calculada, antes de gerar as cobranças. */
    private record Prepared(String description, BigDecimal total, List<BillSplitPolicy.Participant> participants,
                            List<UUID> debtors, BillSplitPolicy.Split split) {}

    private Prepared prepare(UUID accountId, String pixKey, String description, BigDecimal total, Boolean includeMe,
                             List<BillSplitPolicy.Participant> participants) {
        if (description == null || description.isBlank()) throw new ValidationException("Informe o que está sendo dividido");
        String what = description.strip().replaceAll("\\s+", " ");
        if (what.length() > MAX_DESCRIPTION) {
            throw new ValidationException("Descrição com até " + MAX_DESCRIPTION + " caracteres");
        }
        if (total == null) throw new ValidationException("Informe o total da conta");
        BigDecimal value = PixCharges.validAmount(total);
        boolean owner = includeMe == null || includeMe;
        if (participants == null || participants.isEmpty()) throw new ValidationException("Informe quem vai dividir a conta");
        List<UUID> debtors = new ArrayList<>();
        List<BillSplitPolicy.Participant> people = new ArrayList<>();
        for (BillSplitPolicy.Participant p : participants) {
            UUID debtor = p.pixKey() == null || p.pixKey().isBlank() ? null : kageContact(accountId, p.pixKey().strip());
            if (debtor != null && debtors.contains(debtor)) {
                throw new ValidationException("A mesma pessoa aparece duas vezes na divisão");
            }
            debtors.add(debtor);
            String name = debtor != null && (p.name() == null || p.name().isBlank()) ? firstName(debtor) : p.name();
            people.add(new BillSplitPolicy.Participant(name, p.amount(), p.pixKey()));
        }
        return new Prepared(what, value, List.copyOf(people), debtors, BillSplitPolicy.split(value, people, owner));
    }

    /**
     * Confere uma divisão sem gerar nada (a recorrente, antes de guardar): descrição, total, participantes,
     * clientes Kage pela chave e a chave que recebe.
     */
    public void validate(UUID accountId, String pixKey, String description, BigDecimal total, Boolean includeMe,
                         List<BillSplitPolicy.Participant> participants) {
        prepare(accountId, pixKey, description, total, includeMe, participants);
        pixCharges.receivingKey(accountId, pixKey);
    }

    public List<SplitView> list(UUID accountId) {
        return splits.findByAccountId(accountId, LIST_LIMIT).stream().map(this::view).toList();
    }

    public SplitView get(UUID splitId) {
        return view(find(splitId));
    }

    public UUID accountOf(UUID splitId) {
        return find(splitId).accountId();
    }

    /** Quem organizou desiste: as partes não pagas deixam de ser pagas pelo Kage; as pagas continuam pagas. */
    @Transactional
    public SplitView cancel(UUID splitId) {
        Split split = splits.findByIdForUpdate(splitId).orElseThrow(() -> new NotFoundException("Divisão não encontrada"));
        if (split.cancelledAt() != null) throw new BusinessRuleException("A divisão já foi cancelada");
        SplitView current = view(split);
        if ("COMPLETED".equals(current.status())) throw new BusinessRuleException("Todos já pagaram sua parte");
        for (PartView part : current.participants()) {
            // a caminho (PROCESSING) não dá para desfazer: o PIX já saiu de quem pagou
            if ("OPEN".equals(part.status()) || "EXPIRED".equals(part.status())) pixCharges.cancel(part.chargeId());
        }
        splits.cancel(splitId, DomainTime.now());
        return view(find(splitId));
    }

    /**
     * Lembrar quem não pagou: para cada parte em aberto, o texto pronto para quem organizou mandar (WhatsApp,
     * SMS...) com o valor, a validade e o copia e cola. O Kage não conhece o contato dos participantes — eles
     * são só nomes —, então quem manda é quem organizou. Fica registrado quando cada parte foi lembrada.
     */
    @Transactional
    public RemindOutput remind(UUID splitId) {
        Split split = splits.findByIdForUpdate(splitId).orElseThrow(() -> new NotFoundException("Divisão não encontrada"));
        if (split.cancelledAt() != null) throw new BusinessRuleException("A divisão foi cancelada");
        SplitView view = view(split);
        if ("COMPLETED".equals(view.status())) throw new BusinessRuleException("Todos já pagaram sua parte");
        List<PartView> open = view.participants().stream().filter(p -> "OPEN".equals(p.status())).toList();
        if (open.isEmpty()) throw new BusinessRuleException("Nenhuma parte em aberto para lembrar");
        // o banco guarda microssegundos: a resposta mostra o mesmo horário que fica gravado
        LocalDateTime now = DomainTime.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS);
        splits.markPartsReminded(splitId, open.stream().map(PartView::position).toList(), now);
        java.util.Map<Integer, UUID> debtors = new java.util.HashMap<>();
        splits.partsOf(splitId).stream().filter(p -> p.debtorAccountId() != null)
                .forEach(p -> debtors.put(p.position(), p.debtorAccountId()));
        String organizer = debtors.isEmpty() ? null : firstName(split.accountId());
        for (PartView p : open) {
            UUID debtor = debtors.get(p.position());
            if (debtor != null) {
                events.publishSplitPartRequested(new PartRequested(splitId, p.position(), debtor, organizer,
                        split.description(), p.amount(), view.expiresAt(), true));
            }
        }
        List<Reminder> reminders = open.stream().map(p -> new Reminder(p.position(), p.name(), p.amount(),
                p.pixCopyPaste(), reminderText(p.name(), split.description(), p.amount(), view.expiresAt(),
                p.pixCopyPaste()), debtors.containsKey(p.position()))).toList();
        return new RemindOutput(splitId, split.description(), now, reminders);
    }

    static String reminderText(String name, String description, BigDecimal amount, LocalDateTime expiresAt, String code) {
        String until = expiresAt == null ? "" : " (vale até " + expiresAt.format(DAY) + ")";
        return "Oi, " + name + "! Falta a sua parte de \"" + description + "\": " + BillSplitPolicy.money(amount) + until
                + ". É só pagar com este PIX copia e cola:\n" + code;
    }

    private static final java.time.format.DateTimeFormatter DAY = java.time.format.DateTimeFormatter.ofPattern("dd/MM");

    /**
     * Rodada diária (job ou backoffice): avisa quem organizou das divisões que vencem hoje ou amanhã e ainda
     * têm parte em aberto — uma vez por divisão. Cada divisão na própria transação.
     */
    public RunOutput runExpiryReminders(java.time.LocalDate today) {
        if (transactions == null) throw new IllegalStateException("Transações não configuradas");
        List<Split> expiring = splits.findExpiringBetween(today.atStartOfDay(), today.plusDays(2).atStartOfDay());
        int sent = 0;
        for (Split candidate : expiring) {
            try {
                Boolean done = transactions.execute(tx -> remindExpiring(candidate.id(), today));
                if (Boolean.TRUE.equals(done)) sent++;
            } catch (RuntimeException e) {
                logger.warn("Aviso de vencimento da divisão {} fica para a próxima rodada: {}", candidate.id(), e.getMessage());
            }
        }
        return new RunOutput(today, expiring.size(), sent);
    }

    private static final org.slf4j.Logger logger = org.slf4j.LoggerFactory.getLogger(PixSplits.class);

    private boolean remindExpiring(UUID splitId, java.time.LocalDate today) {
        Split split = splits.findByIdForUpdate(splitId).orElseThrow();
        if (split.cancelledAt() != null || split.expiresAt() == null) return false;
        SplitView view = view(split);
        List<PartView> open = view.participants().stream().filter(p -> "OPEN".equals(p.status())).toList();
        if (!"OPEN".equals(view.status()) || open.isEmpty()) return false;
        if (!splits.markExpiryReminded(splitId, DomainTime.now())) return false;
        int daysLeft = (int) java.time.temporal.ChronoUnit.DAYS.between(today, split.expiresAt().toLocalDate());
        events.publishSplitExpiring(new SplitExpiring(splitId, split.accountId(), split.description(), split.expiresAt(),
                daysLeft, open.stream().map(PartView::name).toList(),
                open.stream().map(PartView::amount).reduce(BigDecimal.ZERO, BigDecimal::add)));
        return true;
    }

    /**
     * Um PIX concluiu: se ele pagou a última parte de uma divisão, avisa quem organizou. Roda na transação
     * da conclusão do PIX, depois do {@link PixCharges#paymentCompleted}.
     */
    public void paymentCompleted(UUID transactionId) {
        pixCharges.chargeOfTransaction(transactionId).flatMap(splits::splitOfCharge).ifPresent(splitId -> {
            Split split = splits.findByIdForUpdate(splitId).orElseThrow();
            if (split.cancelledAt() != null) return;
            SplitView view = view(split);
            if (!"COMPLETED".equals(view.status()) || !splits.markCompleted(splitId, DomainTime.now())) return;
            events.publishSplitCompleted(new SplitCompleted(splitId, split.accountId(), split.description(),
                    view.received(), view.paidCount())); // quem recusou não entra na conta de quem pagou
        });
    }

    /**
     * As partes que essa conta deve em divisões de outros clientes Kage, das mais recentes para as mais
     * antigas — com o copia e cola de cada uma e como está (paga, a caminho, vencida...).
     */
    public List<Request> requestsOf(UUID accountId) {
        List<Request> requests = new ArrayList<>();
        java.util.Map<UUID, SplitView> views = new java.util.HashMap<>();
        java.util.Map<UUID, String> organizers = new java.util.HashMap<>();
        for (Part part : splits.findByDebtor(accountId, LIST_LIMIT)) {
            SplitView view = views.computeIfAbsent(part.splitId(), sid -> view(find(sid)));
            PartView mine = view.participants().stream().filter(p -> p.position() == part.position()).findFirst().orElseThrow();
            String organizer = organizers.computeIfAbsent(view.accountId(), this::firstName);
            requests.add(new Request(view.id(), mine.position(), organizer, view.description(), mine.amount(), mine.status(),
                    mine.pixCopyPaste(), view.expiresAt(), mine.paidAt(), view.createdAt(), mine.declinedAt()));
        }
        return List.copyOf(requests);
    }

    /**
     * O copia e cola da parte para quem deve pagar com um toque: a parte tem de ser dessa conta e estar em
     * aberto.
     */
    public String codeToPay(UUID splitId, int position, UUID accountId) {
        Split split = find(splitId);
        Part part = splits.partsOf(splitId).stream()
                .filter(p -> p.position() == position && accountId.equals(p.debtorAccountId())).findFirst()
                .orElseThrow(() -> new NotFoundException("Parte não encontrada"));
        if (split.cancelledAt() != null) throw new BusinessRuleException("A divisão foi cancelada");
        PartView mine = view(split).participants().stream().filter(p -> p.position() == part.position()).findFirst()
                .orElseThrow();
        switch (mine.status()) {
            case "OPEN" -> { return mine.pixCopyPaste(); }
            case "PAID" -> throw new BusinessRuleException("Você já pagou sua parte");
            case "PROCESSING" -> throw new BusinessRuleException("O PIX da sua parte já está a caminho");
            case "EXPIRED" -> throw new BusinessRuleException("O código da sua parte venceu");
            case "DECLINED" -> throw new BusinessRuleException("Você recusou esta parte");
            default -> throw new BusinessRuleException("A cobrança da sua parte foi cancelada");
        }
    }

    /**
     * "Não é comigo": quem deve (cliente Kage informado pela chave PIX) recusa a sua parte. A cobrança dela é
     * cancelada (o código deixa de pagar), ela sai do que falta receber e quem organizou é avisado, com o
     * motivo se houver — e decide o que fazer (cobrar por fora, cancelar a divisão). Só parte em aberto: a
     * caminho ou paga não dá mais. Se as outras já foram pagas, a divisão fica quitada.
     *
     * @param reason opcional, até {@value #MAX_DECLINE_REASON} caracteres
     */
    @Transactional
    public Request decline(UUID splitId, int position, UUID accountId, String reason) {
        String why = reason == null || reason.isBlank() ? null : reason.strip().replaceAll("\\s+", " ");
        if (why != null && why.length() > MAX_DECLINE_REASON) {
            throw new ValidationException("Motivo com até " + MAX_DECLINE_REASON + " caracteres");
        }
        Split split = splits.findByIdForUpdate(splitId).orElseThrow(() -> new NotFoundException("Divisão não encontrada"));
        Part part = splits.partsOf(splitId).stream()
                .filter(p -> p.position() == position && accountId.equals(p.debtorAccountId())).findFirst()
                .orElseThrow(() -> new NotFoundException("Parte não encontrada"));
        if (split.cancelledAt() != null) throw new BusinessRuleException("A divisão foi cancelada");
        PartView mine = partOf(view(split), position);
        switch (mine.status()) {
            case "OPEN" -> { }
            case "PAID" -> throw new BusinessRuleException("Você já pagou sua parte");
            case "PROCESSING" -> throw new BusinessRuleException("O PIX da sua parte já está a caminho");
            case "EXPIRED" -> throw new BusinessRuleException("O código da sua parte venceu");
            case "DECLINED" -> throw new BusinessRuleException("Você já recusou esta parte");
            default -> throw new BusinessRuleException("A cobrança da sua parte foi cancelada");
        }
        pixCharges.cancel(part.chargeId()); // recusa se o PIX acabou de sair (uso único já tomado)
        splits.markPartDeclined(splitId, position, why, DomainTime.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS));
        SplitView after = view(split);
        if ("COMPLETED".equals(after.status())) splits.markCompleted(splitId, DomainTime.now());
        events.publishSplitPartDeclined(new PartDeclined(splitId, position, split.accountId(), part.name(),
                split.description(), part.amount(), why, after.pending()));
        PartView declined = partOf(after, position);
        return new Request(splitId, position, firstName(split.accountId()), split.description(), declined.amount(),
                declined.status(), declined.pixCopyPaste(), after.expiresAt(), declined.paidAt(), split.createdAt(),
                declined.declinedAt());
    }

    /**
     * A parte recusada vai para outra pessoa: uma parte nova no fim da divisão, com o mesmo valor e uma cobrança
     * nova (de uso único, com a mesma validade das outras). Informada pela chave PIX de um cliente Kage, a
     * pessoa recebe o pedido no app (sem nome, vale o dela) — e não pode ser alguém que já está na divisão.
     * A divisão quitada volta a esperar o pagamento dessa parte.
     */
    @Transactional
    public SplitView reassign(UUID splitId, int position, String name, String pixKey) {
        Split split = splits.findByIdForUpdate(splitId).orElseThrow(() -> new NotFoundException("Divisão não encontrada"));
        List<Part> parts = splits.partsOf(splitId);
        Part declined = declinedToResolve(split, parts, position);
        LocalDate today = DomainTime.today();
        Integer validForDays = null;
        if (split.expiresAt() != null) {
            long days = java.time.temporal.ChronoUnit.DAYS.between(today, split.expiresAt().toLocalDate());
            if (days < 1) throw new BusinessRuleException("A divisão vence hoje: fique com a parte ou cobre por fora");
            validForDays = (int) days;
        }
        UUID debtor = pixKey == null || pixKey.isBlank() ? null : kageContact(split.accountId(), pixKey.strip());
        if (debtor != null && parts.stream().anyMatch(p -> debtor.equals(p.debtorAccountId()))) {
            throw new ValidationException("A mesma pessoa aparece duas vezes na divisão");
        }
        String who = BillSplitPolicy.name(debtor != null && (name == null || name.isBlank()) ? firstName(debtor) : name);
        int newPosition = parts.stream().mapToInt(Part::position).max().orElse(0) + 1;
        PixCharges.ChargeView charge = pixCharges.create(split.accountId(), split.pixKey(), declined.amount(),
                message(split.pixKey(), split.description(), who), true, validForDays);
        splits.insertPart(new Part(splitId, newPosition, who, declined.amount(), charge.id(), null, debtor));
        splits.markPartResolved(splitId, position, "REASSIGNED", newPosition, DomainTime.now());
        if (split.completedAt() != null) splits.reopen(splitId);
        if (debtor != null) {
            events.publishSplitPartRequested(new PartRequested(splitId, newPosition, debtor, firstName(split.accountId()),
                    split.description(), declined.amount(), charge.expiresAt(), false));
        }
        return view(find(splitId));
    }

    /** Quem organizou fica com a parte recusada: o valor soma na parte dele (que não é cobrada). */
    @Transactional
    public SplitView absorb(UUID splitId, int position) {
        Split split = splits.findByIdForUpdate(splitId).orElseThrow(() -> new NotFoundException("Divisão não encontrada"));
        Part declined = declinedToResolve(split, splits.partsOf(splitId), position);
        splits.markPartResolved(splitId, position, "ABSORBED", null, DomainTime.now());
        splits.addToOwnerAmount(splitId, declined.amount());
        return view(find(splitId));
    }

    private static Part declinedToResolve(Split split, List<Part> parts, int position) {
        if (split.cancelledAt() != null) throw new BusinessRuleException("A divisão foi cancelada");
        Part part = parts.stream().filter(p -> p.position() == position).findFirst()
                .orElseThrow(() -> new NotFoundException("Parte não encontrada"));
        if (part.declinedAt() == null) throw new BusinessRuleException("Só dá para repassar uma parte recusada");
        if ("REASSIGNED".equals(part.resolution())) throw new BusinessRuleException("A parte já foi repassada");
        if ("ABSORBED".equals(part.resolution())) throw new BusinessRuleException("Você já ficou com esta parte");
        return part;
    }

    private static PartView partOf(SplitView view, int position) {
        return view.participants().stream().filter(p -> p.position() == position).findFirst().orElseThrow();
    }

    /** A conta Kage dona da chave PIX do participante (não pode ser a de quem organizou). */
    private UUID kageContact(UUID organizerAccountId, String key) {
        if (pixKeys == null) throw new IllegalStateException("Chaves PIX não configuradas");
        PixKey found = pixKeys.findByKeyValue(key).filter(k -> k.getKeyStatus() == PixKeyStatus.ACTIVE)
                .orElseThrow(() -> new BusinessRuleException("A chave PIX " + key + " não é de um cliente Kage"));
        if (found.getAccountId().equals(organizerAccountId)) {
            throw new BusinessRuleException("A chave PIX " + key + " é sua: para entrar na divisão, use includeMe");
        }
        return found.getAccountId();
    }

    /** O primeiro nome do titular da conta ("Maria"); sem cadastro, "Um cliente Kage". */
    private String firstName(UUID accountId) {
        if (holders == null) return "Um cliente Kage";
        return holders.holderOf(accountId).map(AccountHolderDirectory.Holder::name)
                .filter(n -> n != null && !n.isBlank()).map(n -> n.strip().split("\\s+")[0]).orElse("Um cliente Kage");
    }

    /** "Jantar - Ana", cortando a descrição se o código não comporta (o nome fica inteiro sempre que dá). */
    static String message(String key, String description, String name) {
        int room = Math.min(PixCharges.MAX_MESSAGE, PixBrCode.maxInfoLength(key));
        String full = description + " - " + name;
        if (full.length() <= room) return full;
        int cut = room - name.length() - 3;
        if (cut >= 3) return description.substring(0, cut).strip() + " - " + name;
        return room >= 1 ? name.substring(0, Math.min(name.length(), room)) : null;
    }

    private SplitView view(Split split) {
        List<PartView> parts = new ArrayList<>();
        BigDecimal received = BigDecimal.ZERO;
        BigDecimal pending = BigDecimal.ZERO;
        LocalDateTime expiresAt = null;
        int paid = 0;
        int declined = 0;
        for (Part part : splits.partsOf(split.id())) {
            PixCharges.ChargeView charge = pixCharges.get(part.chargeId());
            expiresAt = charge.expiresAt();
            PixCharges.PaymentView done = charge.payments().stream().filter(p -> p.status().equals("COMPLETED"))
                    .findFirst().orElse(null);
            boolean processing = charge.payments().stream().anyMatch(p -> p.status().equals("PROCESSING"));
            String status = part.declinedAt() != null ? "DECLINED"
                    : "OPEN".equals(charge.status()) && processing ? "PROCESSING" : charge.status();
            if ("PAID".equals(status)) paid++;
            else if ("DECLINED".equals(status)) declined++;
            else pending = pending.add(part.amount());
            received = received.add(charge.received());
            parts.add(new PartView(part.position(), part.name(), part.amount(), part.chargeId(), charge.pixCopyPaste(),
                    status, done == null ? null : done.payerName(), done == null ? null : done.paidAt(), part.remindedAt(),
                    part.debtorAccountId() != null, part.declinedAt(), part.declineReason(), part.resolution(),
                    part.reassignedTo()));
        }
        boolean anyOpen = parts.stream().anyMatch(p -> p.status().equals("OPEN") || p.status().equals("PROCESSING"));
        String status = split.cancelledAt() != null ? "CANCELLED"
                // quem recusou não conta: os demais pagaram, a divisão está quitada
                : paid > 0 && paid + declined == parts.size() ? "COMPLETED"
                : anyOpen ? "OPEN"
                // nada mais a receber: venceu, ou a cobrança de cada parte que faltava foi cancelada uma a uma
                : parts.stream().anyMatch(p -> p.status().equals("EXPIRED")) ? "EXPIRED" : "CANCELLED";
        return new SplitView(split.id(), split.accountId(), split.pixKey(), split.description(), split.total(),
                split.ownerAmount(), status, parts.size(), paid, received, pending, split.createdAt(), expiresAt,
                split.cancelledAt(), split.completedAt(), List.copyOf(parts));
    }

    private Split find(UUID splitId) {
        return splits.findById(splitId).orElseThrow(() -> new NotFoundException("Divisão não encontrada"));
    }
}
