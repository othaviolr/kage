package com.kage.card.infrastructure.controller;

import com.kage.auth.infrastructure.security.AccessGuard;
import com.kage.card.application.usecase.CardSubscriptions;
import com.kage.card.application.usecase.VirtualCards;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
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

    /** Teto do total mensal das assinaturas e quanto dele já está em uso (404 sem teto). */
    @GetMapping("/cap")
    public ResponseEntity<CardSubscriptions.Cap> cap(@PathVariable UUID id) {
        accessGuard.checkCard(id);
        return ResponseEntity.ok(cardSubscriptions.cap(id));
    }

    /** Cria ou troca o teto: uma assinatura nova ou um reajuste que passe dele avisa. */
    @PutMapping("/cap")
    public ResponseEntity<CardSubscriptions.Cap> setCap(@PathVariable UUID id, @RequestBody CapRequest request) {
        accessGuard.checkCard(id);
        return ResponseEntity.ok(cardSubscriptions.setCap(id, request == null ? null : request.amount()));
    }

    @DeleteMapping("/cap")
    public ResponseEntity<Void> removeCap(@PathVariable UUID id) {
        accessGuard.checkCard(id);
        cardSubscriptions.removeCap(id);
        return ResponseEntity.noContent().build();
    }

    /** @param amount o teto do total mensal, em reais */
    public record CapRequest(java.math.BigDecimal amount) {}

    /** Quanto deixou de pagar no ano pausando e cancelando assinaturas ({@code year} vazio = o ano de hoje). */
    @GetMapping("/savings")
    public ResponseEntity<CardSubscriptions.Savings> savings(@PathVariable UUID id,
                                                            @org.springframework.web.bind.annotation.RequestParam(required = false) Integer year) {
        accessGuard.checkCard(id);
        return ResponseEntity.ok(cardSubscriptions.savings(id, year));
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

    /** Dá um nome à assinatura (vale na lista, nos avisos e no cartão virtual criado depois). */
    @PutMapping("/{subscriptionId}/name")
    public ResponseEntity<CardSubscriptions.Item> rename(@PathVariable UUID id, @PathVariable UUID subscriptionId,
                                                         @RequestBody NameRequest request) {
        accessGuard.checkCard(id);
        return ResponseEntity.ok(cardSubscriptions.rename(id, subscriptionId, request.name()));
    }

    /** Volta ao nome da 1ª cobrança. */
    @DeleteMapping("/{subscriptionId}/name")
    public ResponseEntity<CardSubscriptions.Item> resetName(@PathVariable UUID id, @PathVariable UUID subscriptionId) {
        accessGuard.checkCard(id);
        return ResponseEntity.ok(cardSubscriptions.resetName(id, subscriptionId));
    }

    public record NameRequest(String name) {}

    /** Pausa até {@code resumeOn}: o virtual exclusivo recusa as cobranças até a véspera e volta sozinho nesse dia. */
    @PutMapping("/{subscriptionId}/pause")
    public ResponseEntity<CardSubscriptions.Item> pause(@PathVariable UUID id, @PathVariable UUID subscriptionId,
                                                        @RequestBody PauseRequest request) {
        accessGuard.checkCard(id);
        return ResponseEntity.ok(cardSubscriptions.pause(id, subscriptionId, request == null ? null : request.resumeOn()));
    }

    /** Acaba a pausa agora. */
    @DeleteMapping("/{subscriptionId}/pause")
    public ResponseEntity<CardSubscriptions.Item> resume(@PathVariable UUID id, @PathVariable UUID subscriptionId) {
        accessGuard.checkCard(id);
        return ResponseEntity.ok(cardSubscriptions.resume(id, subscriptionId));
    }

    /** @param resumeOn o dia em que a assinatura volta a aceitar cobranças */
    public record PauseRequest(java.time.LocalDate resumeOn) {}

    /** Cartão virtual exclusivo da assinatura: devolve número, CVV e validade para cadastrar no site. */
    @PostMapping("/{subscriptionId}/virtual-card")
    public ResponseEntity<VirtualCards.Details> createVirtualCard(@PathVariable UUID id, @PathVariable UUID subscriptionId,
                                                                  @RequestBody(required = false) VirtualCardRequest request) {
        accessGuard.checkCard(id);
        return ResponseEntity.status(HttpStatus.CREATED).body(cardSubscriptions.createVirtualCard(id, subscriptionId,
                request == null ? null : request.monthlyLimit()));
    }

    /** @param monthlyLimit teto por fatura do virtual; nulo = sem teto */
    public record VirtualCardRequest(java.math.BigDecimal monthlyLimit) {}

    /** Apaga o virtual exclusivo: a próxima cobrança da assinatura é recusada. */
    @DeleteMapping("/{subscriptionId}/virtual-card")
    public ResponseEntity<VirtualCards.Output> deleteVirtualCard(@PathVariable UUID id, @PathVariable UUID subscriptionId) {
        accessGuard.checkCard(id);
        return ResponseEntity.ok(cardSubscriptions.deleteVirtualCard(id, subscriptionId));
    }

    @DeleteMapping("/{subscriptionId}/dismissed")
    public ResponseEntity<CardSubscriptions.Item> restore(@PathVariable UUID id, @PathVariable UUID subscriptionId) {
        accessGuard.checkCard(id);
        return ResponseEntity.ok(cardSubscriptions.restore(id, subscriptionId));
    }
}
