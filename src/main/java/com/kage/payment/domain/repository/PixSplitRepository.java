package com.kage.payment.domain.repository;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Contas divididas com PIX: cada parte é uma cobrança PIX ({@link PixChargeRepository}). */
public interface PixSplitRepository {

    /**
     * @param ownerAmount      a parte de quem organizou; nula se ele não entrou na divisão
     * @param expiresAt        a validade das partes; nula = sem validade
     * @param expiryRemindedAt quando quem organizou foi avisado de que a divisão ia vencer
     */
    record Split(UUID id, UUID accountId, String pixKey, String description, BigDecimal total, BigDecimal ownerAmount,
                 LocalDateTime createdAt, LocalDateTime cancelledAt, LocalDateTime completedAt, LocalDateTime expiresAt,
                 LocalDateTime expiryRemindedAt) {}

    /**
     * @param remindedAt      a última vez que quem organizou pediu o lembrete desta parte
     * @param debtorAccountId a conta Kage de quem deve esta parte (informado pela chave PIX); nula = só o nome
     * @param declinedAt      quando quem deve recusou a parte ("não é comigo"); nula = não recusou
     * @param declineReason   o motivo que ele deu; nulo se não deu
     */
    record Part(UUID splitId, int position, String name, BigDecimal amount, UUID chargeId, LocalDateTime remindedAt,
                UUID debtorAccountId, LocalDateTime declinedAt, String declineReason) {
        public Part(UUID splitId, int position, String name, BigDecimal amount, UUID chargeId, LocalDateTime remindedAt) {
            this(splitId, position, name, amount, chargeId, remindedAt, null);
        }

        public Part(UUID splitId, int position, String name, BigDecimal amount, UUID chargeId, LocalDateTime remindedAt,
                    UUID debtorAccountId) {
            this(splitId, position, name, amount, chargeId, remindedAt, debtorAccountId, null, null);
        }
    }

    void insert(Split split, List<Part> parts);

    Optional<Split> findById(UUID id);

    /** Trava a divisão até o fim da transação (dois últimos pagamentos ao mesmo tempo avisam uma vez). */
    Optional<Split> findByIdForUpdate(UUID id);

    /** Mais recentes primeiro. */
    List<Split> findByAccountId(UUID accountId, int limit);

    /** Na ordem em que as pessoas foram informadas. */
    List<Part> partsOf(UUID splitId);

    /** As partes que essa conta Kage deve, das divisões mais recentes para as mais antigas. */
    List<Part> findByDebtor(UUID debtorAccountId, int limit);

    /** A divisão de que essa cobrança é uma parte. */
    Optional<UUID> splitOfCharge(UUID chargeId);

    void cancel(UUID id, LocalDateTime at);

    /** @return false se já estava marcada (o aviso já saiu) */
    boolean markCompleted(UUID id, LocalDateTime at);

    /** @return false se a parte já estava recusada */
    boolean markPartDeclined(UUID splitId, int position, String reason, LocalDateTime at);

    void markPartsReminded(UUID splitId, List<Integer> positions, LocalDateTime at);

    /** Abertas (nem canceladas nem quitadas), sem o aviso de vencimento, vencendo em [{@code from}, {@code to}). */
    List<Split> findExpiringBetween(LocalDateTime from, LocalDateTime to);

    /** @return false se o aviso de vencimento já tinha saído */
    boolean markExpiryReminded(UUID id, LocalDateTime at);
}
