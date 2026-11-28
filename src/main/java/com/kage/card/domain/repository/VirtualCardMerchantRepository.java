package com.kage.card.domain.repository;

import java.time.LocalDateTime;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** Cartões virtuais presos a um estabelecimento (o da assinatura): só compram dele. */
public interface VirtualCardMerchantRepository {

    /** @param merchantKey a chave do estabelecimento ({@code SubscriptionPolicy.merchantKey}) */
    record Merchant(String merchantKey, String merchantName) {}

    void insert(UUID virtualCardId, UUID cardId, Merchant merchant, LocalDateTime at);

    Optional<Merchant> find(UUID virtualCardId);

    /** Os presos de um cartão, pelo id do virtual. */
    Map<UUID, Merchant> findByCardId(UUID cardId);
}
