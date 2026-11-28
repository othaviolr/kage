package com.kage.payment.domain.repository;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Contas divididas com PIX: cada parte é uma cobrança PIX ({@link PixChargeRepository}). */
public interface PixSplitRepository {

    /** @param ownerAmount a parte de quem organizou; nula se ele não entrou na divisão */
    record Split(UUID id, UUID accountId, String pixKey, String description, BigDecimal total, BigDecimal ownerAmount,
                 LocalDateTime createdAt, LocalDateTime cancelledAt, LocalDateTime completedAt) {}

    record Part(UUID splitId, int position, String name, BigDecimal amount, UUID chargeId) {}

    void insert(Split split, List<Part> parts);

    Optional<Split> findById(UUID id);

    /** Trava a divisão até o fim da transação (dois últimos pagamentos ao mesmo tempo avisam uma vez). */
    Optional<Split> findByIdForUpdate(UUID id);

    /** Mais recentes primeiro. */
    List<Split> findByAccountId(UUID accountId, int limit);

    /** Na ordem em que as pessoas foram informadas. */
    List<Part> partsOf(UUID splitId);

    /** A divisão de que essa cobrança é uma parte. */
    Optional<UUID> splitOfCharge(UUID chargeId);

    void cancel(UUID id, LocalDateTime at);

    /** @return false se já estava marcada (o aviso já saiu) */
    boolean markCompleted(UUID id, LocalDateTime at);
}
