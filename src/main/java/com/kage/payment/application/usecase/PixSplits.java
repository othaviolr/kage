package com.kage.payment.application.usecase;

import com.kage.payment.domain.repository.PixSplitRepository;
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
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Dividir a conta com PIX: o cliente informa o total, a descrição e quem vai pagar (com valor combinado
 * ou não), e o Kage divide ({@link BillSplitPolicy}) e gera uma cobrança PIX de <b>uso único</b> para cada
 * parte ({@link PixCharges}), com a mensagem "descrição - nome". Cada um paga a sua pelo copia e cola, de
 * qualquer banco; a divisão mostra quem já pagou, quanto entrou e quanto falta. Quem organizou recebe o
 * "Cobrança paga" de cada parte e, quando a última é paga, o aviso de que todos pagaram.
 */
public class PixSplits {

    static final int LIST_LIMIT = 50;
    static final int MAX_DESCRIPTION = 40;

    /**
     * @param status    OPEN, PROCESSING (o PIX está a caminho), PAID, EXPIRED ou CANCELLED
     * @param payerName quem pagou (o PIX concluído); nulo enquanto não pagou
     */
    public record PartView(int position, String name, BigDecimal amount, UUID chargeId, String pixCopyPaste,
                           String status, String payerName, LocalDateTime paidAt, LocalDateTime lastRemindedAt) {}

    /** O que mandar para quem falta pagar: o texto pronto (com o copia e cola) para colar numa conversa. */
    public record Reminder(int position, String name, BigDecimal amount, String pixCopyPaste, String text) {}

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

    public PixSplits(PixSplitRepository splits, PixCharges pixCharges, PixEventPublisher events) {
        this(splits, pixCharges, events, null);
    }

    /** @param transactions a rodada dos avisos de vencimento grava cada divisão na própria transação */
    public PixSplits(PixSplitRepository splits, PixCharges pixCharges, PixEventPublisher events,
                     org.springframework.transaction.support.TransactionTemplate transactions) {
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
        if (description == null || description.isBlank()) throw new ValidationException("Informe o que está sendo dividido");
        String what = description.strip().replaceAll("\\s+", " ");
        if (what.length() > MAX_DESCRIPTION) {
            throw new ValidationException("Descrição com até " + MAX_DESCRIPTION + " caracteres");
        }
        if (total == null) throw new ValidationException("Informe o total da conta");
        BigDecimal value = PixCharges.validAmount(total);
        boolean owner = includeMe == null || includeMe;
        BillSplitPolicy.Split split = BillSplitPolicy.split(value, participants, owner);
        if (pixKey == null || pixKey.isBlank()) throw new ValidationException("Escolha a chave PIX que vai receber");
        String key = pixKey.strip();

        UUID id = UUID.randomUUID();
        List<Part> parts = new ArrayList<>();
        LocalDateTime expiresAt = null;
        for (int i = 0; i < participants.size(); i++) {
            String name = BillSplitPolicy.name(participants.get(i).name());
            PixCharges.ChargeView charge = pixCharges.create(accountId, key, split.parts().get(i), message(key, what, name),
                    true, validForDays);
            parts.add(new Part(id, i + 1, name, split.parts().get(i), charge.id(), null));
            if (i == 0) expiresAt = charge.expiresAt();
        }
        splits.insert(new Split(id, accountId, key, what, value, split.ownerAmount(), DomainTime.now(), null, null,
                expiresAt, null), parts);
        return view(find(id));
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
        List<Reminder> reminders = open.stream().map(p -> new Reminder(p.position(), p.name(), p.amount(),
                p.pixCopyPaste(), reminderText(p.name(), split.description(), p.amount(), view.expiresAt(),
                p.pixCopyPaste()))).toList();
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
                    view.received(), view.participantCount()));
        });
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
        for (Part part : splits.partsOf(split.id())) {
            PixCharges.ChargeView charge = pixCharges.get(part.chargeId());
            expiresAt = charge.expiresAt();
            PixCharges.PaymentView done = charge.payments().stream().filter(p -> p.status().equals("COMPLETED"))
                    .findFirst().orElse(null);
            boolean processing = charge.payments().stream().anyMatch(p -> p.status().equals("PROCESSING"));
            String status = "OPEN".equals(charge.status()) && processing ? "PROCESSING" : charge.status();
            if ("PAID".equals(status)) paid++;
            else pending = pending.add(part.amount());
            received = received.add(charge.received());
            parts.add(new PartView(part.position(), part.name(), part.amount(), part.chargeId(), charge.pixCopyPaste(),
                    status, done == null ? null : done.payerName(), done == null ? null : done.paidAt(), part.remindedAt()));
        }
        boolean anyOpen = parts.stream().anyMatch(p -> p.status().equals("OPEN") || p.status().equals("PROCESSING"));
        String status = split.cancelledAt() != null ? "CANCELLED"
                : paid == parts.size() ? "COMPLETED"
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
