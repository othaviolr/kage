package com.kage.card.infrastructure.controller;

import com.kage.auth.infrastructure.security.AccessGuard;
import com.kage.card.application.usecase.CardSubscriptions;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * Assinaturas no cartão: o que cobra todo mês, quanto custa por mês e por ano, e o aviso quando o valor
 * muda. {@code PUT .../dismissed} = "não é assinatura"; {@code DELETE .../dismissed} desfaz.
 */
@RestController
@RequestMapping("/api/cards/{id}/subscriptions")
public class CardSubscriptionController {

    private final CardSubscriptions cardSubscriptions;
    private final AccessGuard accessGuard;

    public CardSubscriptionController(CardSubscriptions cardSubscriptions, AccessGuard accessGuard) {
        this.cardSubscriptions = cardSubscriptions;
        this.accessGuard = accessGuard;
    }

    @GetMapping
    public ResponseEntity<CardSubscriptions.Output> list(@PathVariable UUID id) {
        accessGuard.checkCard(id);
        return ResponseEntity.ok(cardSubscriptions.list(id));
    }

    @GetMapping("/{subscriptionId}")
    public ResponseEntity<CardSubscriptions.Item> get(@PathVariable UUID id, @PathVariable UUID subscriptionId) {
        accessGuard.checkCard(id);
        return ResponseEntity.ok(cardSubscriptions.get(id, subscriptionId));
    }

    @PutMapping("/{subscriptionId}/dismissed")
    public ResponseEntity<CardSubscriptions.Item> dismiss(@PathVariable UUID id, @PathVariable UUID subscriptionId) {
        accessGuard.checkCard(id);
        return ResponseEntity.ok(cardSubscriptions.dismiss(id, subscriptionId));
    }

    @DeleteMapping("/{subscriptionId}/dismissed")
    public ResponseEntity<CardSubscriptions.Item> restore(@PathVariable UUID id, @PathVariable UUID subscriptionId) {
        accessGuard.checkCard(id);
        return ResponseEntity.ok(cardSubscriptions.restore(id, subscriptionId));
    }
}
