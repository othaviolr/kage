package com.kage.payment.infrastructure.controller;

import com.kage.auth.infrastructure.security.AccessGuard;
import com.kage.payment.application.usecase.PixSplits;
import com.kage.payment.domain.service.BillSplitPolicy;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/** Dividir a conta com PIX: só o dono da conta que recebe cria, vê e cancela. */
@RestController
@RequestMapping("/api/pix/splits")
public class PixSplitController {

    private final PixSplits pixSplits;
    private final AccessGuard accessGuard;

    public PixSplitController(PixSplits pixSplits, AccessGuard accessGuard) {
        this.pixSplits = pixSplits;
        this.accessGuard = accessGuard;
    }

    @PostMapping
    public ResponseEntity<PixSplits.SplitView> create(@RequestBody CreateRequest request) {
        accessGuard.checkAccount(request.accountId());
        List<BillSplitPolicy.Participant> participants = request.participants() == null ? List.of()
                : request.participants().stream().map(p -> new BillSplitPolicy.Participant(p.name(), p.amount())).toList();
        return ResponseEntity.status(HttpStatus.CREATED).body(pixSplits.create(request.accountId(), request.pixKey(),
                request.description(), request.total(), request.includeMe(), request.validForDays(), participants));
    }

    @GetMapping
    public ResponseEntity<List<PixSplits.SplitView>> list(@RequestParam UUID accountId) {
        accessGuard.checkAccount(accountId);
        return ResponseEntity.ok(pixSplits.list(accountId));
    }

    @GetMapping("/{splitId}")
    public ResponseEntity<PixSplits.SplitView> get(@PathVariable UUID splitId) {
        accessGuard.checkAccount(pixSplits.accountOf(splitId));
        return ResponseEntity.ok(pixSplits.get(splitId));
    }

    /** Os textos prontos para quem organizou mandar a quem ainda não pagou (com o copia e cola de cada um). */
    @PostMapping("/{splitId}/reminders")
    public ResponseEntity<PixSplits.RemindOutput> remind(@PathVariable UUID splitId) {
        accessGuard.checkAccount(pixSplits.accountOf(splitId));
        return ResponseEntity.ok(pixSplits.remind(splitId));
    }

    @DeleteMapping("/{splitId}")
    public ResponseEntity<PixSplits.SplitView> cancel(@PathVariable UUID splitId) {
        accessGuard.checkAccount(pixSplits.accountOf(splitId));
        return ResponseEntity.ok(pixSplits.cancel(splitId));
    }

    /**
     * @param includeMe    nulo = sim: quem organizou fica com uma parte (sem cobrança)
     * @param validForDays nulo = sem validade; de 1 a 365
     */
    public record CreateRequest(UUID accountId, String pixKey, String description, BigDecimal total, Boolean includeMe,
                                Integer validForDays, List<ParticipantRequest> participants) {}

    /** @param amount nulo = parte igual do que sobra */
    public record ParticipantRequest(String name, BigDecimal amount) {}
}
