package com.kage.card.domain.repository;

import com.kage.shared.domain.valueobject.Money;

import java.time.LocalDateTime;
import java.util.Optional;
import java.util.UUID;

/** Teto por fatura de cada cartão virtual (sem linha = sem teto: vale o limite do cartão). */
public interface VirtualCardLimitRepository {

    Optional<Money> find(UUID virtualCardId);

    /** Cria ou troca. */
    void save(UUID virtualCardId, UUID cardId, Money limit, LocalDateTime at);

    /** @return false se não tinha teto */
    boolean delete(UUID virtualCardId);
}
