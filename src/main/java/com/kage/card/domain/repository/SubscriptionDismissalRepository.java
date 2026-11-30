package com.kage.card.domain.repository;

import java.time.LocalDateTime;
import java.util.Set;
import java.util.UUID;

/**
 * Estabelecimentos que o cliente disse que não são assinatura (pela chave do {@code SubscriptionPolicy.merchantKey}),
 * e os lembretes de próxima cobrança já enviados.
 */
public interface SubscriptionDismissalRepository {

    Set<String> findByCardId(UUID cardId);

    boolean isDismissed(UUID cardId, String merchantKey);

    /** @return false se já estava dispensada */
    boolean dismiss(UUID cardId, String merchantKey, LocalDateTime at);

    /** @return false se não estava dispensada */
    boolean restore(UUID cardId, String merchantKey);

    /** Nomes que o cliente deu às assinaturas, pela chave do estabelecimento. */
    java.util.Map<String, String> namesOf(UUID cardId);

    /** Cria ou troca o nome. */
    void rename(UUID cardId, String merchantKey, String name, LocalDateTime at);

    /** @return false se não tinha nome dado pelo cliente */
    boolean clearName(UUID cardId, String merchantKey);

    /** @return false se o lembrete dessa cobrança (estabelecimento e data esperada) já saiu */
    boolean markReminded(UUID cardId, String merchantKey, java.time.LocalDate chargeDate, LocalDateTime at);

    /** Teto do total mensal das assinaturas; vazio = sem teto. */
    java.util.Optional<java.math.BigDecimal> capOf(UUID cardId);

    /** Cria ou troca o teto. */
    void saveCap(UUID cardId, java.math.BigDecimal amount, LocalDateTime at);

    /** @return false se não tinha teto */
    boolean deleteCap(UUID cardId);
}
