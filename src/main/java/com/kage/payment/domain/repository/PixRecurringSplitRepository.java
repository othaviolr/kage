package com.kage.payment.domain.repository;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Divisões recorrentes: a configuração, quem divide e a divisão gerada em cada mês. */
public interface PixRecurringSplitRepository {

    /**
     * @param nextRunOn o dia da próxima divisão; {@code stoppedAt} preenchido = não gera mais
     * @param updatedAt a última edição; nula = nunca foi editada
     */
    record Recurring(UUID id, UUID accountId, String pixKey, String description, BigDecimal total, boolean includeMe,
                     int dayOfMonth, int validForDays, LocalDate nextRunOn, LocalDateTime createdAt,
                     LocalDateTime stoppedAt, LocalDateTime updatedAt) {

        public Recurring(UUID id, UUID accountId, String pixKey, String description, BigDecimal total, boolean includeMe,
                         int dayOfMonth, int validForDays, LocalDate nextRunOn, LocalDateTime createdAt,
                         LocalDateTime stoppedAt) {
            this(id, accountId, pixKey, description, total, includeMe, dayOfMonth, validForDays, nextRunOn, createdAt,
                    stoppedAt, null);
        }
    }

    /** Como foi informado: nome e/ou chave PIX; {@code amount} nulo = parte igual do que sobra. */
    record Participant(int position, String name, BigDecimal amount, String pixKey) {}

    /** O mês {@code period} (yyyy-MM): a divisão gerada ou o motivo de não ter saído. */
    record Run(String period, UUID splitId, String failure, LocalDateTime createdAt) {}

    void insert(Recurring recurring, List<Participant> participants);

    Optional<Recurring> findById(UUID id);

    /** Trava até o fim da transação (o job e a criação não geram o mesmo mês duas vezes). */
    Optional<Recurring> findByIdForUpdate(UUID id);

    /** Mais recentes primeiro. */
    List<Recurring> findByAccountId(UUID accountId, int limit);

    List<Participant> participantsOf(UUID id);

    /** As ativas com a próxima divisão até {@code date}. */
    List<UUID> findDue(LocalDate date);

    /** @return false se o mês já tinha registro */
    boolean insertRun(UUID id, String period, UUID splitId, String failure, LocalDateTime at);

    /** Mais recentes primeiro. */
    List<Run> runsOf(UUID id);

    void scheduleNext(UUID id, LocalDate nextRunOn);

    void stop(UUID id, LocalDateTime at);

    /** Grava a configuração editada (chave, descrição, total, includeMe, dia, validade, próxima e updatedAt). */
    void update(Recurring recurring);

    /** Troca quem divide pela lista nova. */
    void replaceParticipants(UUID id, List<Participant> participants);
}
