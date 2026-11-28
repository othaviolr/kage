package com.kage.card.infrastructure.controller;

import com.kage.auth.infrastructure.security.AccessGuard;
import com.kage.card.application.usecase.VirtualCardLimits;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.util.UUID;

/** Teto por fatura de um cartão virtual: a compra que passaria dele é recusada. */
@RestController
@RequestMapping("/api/cards/{id}/virtual-cards/{virtualCardId}/limit")
public class VirtualCardLimitController {

    private final VirtualCardLimits virtualCardLimits;
    private final AccessGuard accessGuard;

    public VirtualCardLimitController(VirtualCardLimits virtualCardLimits, AccessGuard accessGuard) {
        this.virtualCardLimits = virtualCardLimits;
        this.accessGuard = accessGuard;
    }

    @GetMapping
    public ResponseEntity<VirtualCardLimits.Output> get(@PathVariable UUID id, @PathVariable UUID virtualCardId) {
        accessGuard.checkCard(id);
        return ResponseEntity.ok(virtualCardLimits.get(id, virtualCardId));
    }

    @PutMapping
    public ResponseEntity<VirtualCardLimits.Output> set(@PathVariable UUID id, @PathVariable UUID virtualCardId,
                                                        @RequestBody LimitRequest request) {
        accessGuard.checkCard(id);
        return ResponseEntity.ok(virtualCardLimits.set(id, virtualCardId, request.amount()));
    }

    @DeleteMapping
    public ResponseEntity<Void> remove(@PathVariable UUID id, @PathVariable UUID virtualCardId) {
        accessGuard.checkCard(id);
        virtualCardLimits.remove(id, virtualCardId);
        return ResponseEntity.noContent().build();
    }

    public record LimitRequest(BigDecimal amount) {}
}
