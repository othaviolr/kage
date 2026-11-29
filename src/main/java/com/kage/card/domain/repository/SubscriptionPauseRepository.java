package com.kage.card.domain.repository;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Pausas de assinatura: o virtual exclusivo bloqueado por um tempo, e o histórico delas. */
public interface SubscriptionPauseRepository {

    /**
     * @param resumesOn o dia em que volta (a pausa vale até a véspera)
     * @param endedOn     quando acabou de fato; nulo = em andamento
     */
    record Pause(UUID id, UUID cardId, String merchantKey, UUID virtualCardId, LocalDate pausedOn,
                 LocalDate resumesOn, LocalDate endedOn) {

        public boolean isOpen() {
            return endedOn == null;
        }

        /** O dia em que deixou (ou vai deixar) de valer. */
        public LocalDate end() {
            return endedOn != null && endedOn.isBefore(resumesOn) ? endedOn : resumesOn;
        }
    }

    void insert(Pause pause, LocalDateTime at);

    /** A pausa em andamento do virtual, se houver. */
    Optional<Pause> findOpen(UUID virtualCardId);

    /** Todas as do cartão (as em andamento e as que já acabaram). */
    List<Pause> findByCardId(UUID cardId);

    /** As em andamento que voltam até {@code date} (inclusive). */
    List<Pause> findOpenEndingBy(LocalDate date);

    void changeUntil(UUID pauseId, LocalDate until);

    void end(UUID pauseId, LocalDate endedOn);
}
