package com.kage.card.domain.repository;

import java.time.LocalDateTime;
import java.util.Set;
import java.util.UUID;

/** Estabelecimentos que o cliente disse que não são assinatura (pela chave do {@code SubscriptionPolicy.merchantKey}). */
public interface SubscriptionDismissalRepository {

    Set<String> findByCardId(UUID cardId);

    boolean isDismissed(UUID cardId, String merchantKey);

    /** @return false se já estava dispensada */
    boolean dismiss(UUID cardId, String merchantKey, LocalDateTime at);

    /** @return false se não estava dispensada */
    boolean restore(UUID cardId, String merchantKey);
}
