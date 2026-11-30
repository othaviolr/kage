package com.kage.payment.infrastructure.controller;

import com.kage.auth.infrastructure.security.AccessGuard;
import com.kage.payment.application.usecase.PixRecurringSplits;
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

/** Divisão recorrente: a mesma conta dividida todo mês. Só o dono da conta que recebe cria, vê e para. */
@RestController
@RequestMapping("/api/pix/recurring-splits")
public class PixRecurringSplitController {

    private final PixRecurringSplits recurringSplits;
    private final AccessGuard accessGuard;

    public PixRecurringSplitController(PixRecurringSplits recurringSplits, AccessGuard accessGuard) {
        this.recurringSplits = recurringSplits;
        this.accessGuard = accessGuard;
    }

    @PostMapping
    public ResponseEntity<PixRecurringSplits.RecurringView> create(@RequestBody CreateRequest request) {
        accessGuard.checkAccount(request.accountId());
        List<BillSplitPolicy.Participant> participants = request.participants() == null ? List.of()
                : request.participants().stream()
                .map(p -> new BillSplitPolicy.Participant(p.name(), p.amount(), p.pixKey())).toList();
        return ResponseEntity.status(HttpStatus.CREATED).body(recurringSplits.create(request.accountId(), request.pixKey(),
                request.description(), request.total(), request.includeMe(), request.dayOfMonth(), request.validForDays(),
                participants));
    }

    @GetMapping
    public ResponseEntity<List<PixRecurringSplits.RecurringView>> list(@RequestParam UUID accountId) {
        accessGuard.checkAccount(accountId);
        return ResponseEntity.ok(recurringSplits.list(accountId));
    }

    /** A configuração e o histórico, mês a mês, de quem pagou. */
    @GetMapping("/{id}")
    public ResponseEntity<PixRecurringSplits.RecurringView> get(@PathVariable UUID id) {
        accessGuard.checkAccount(recurringSplits.accountOf(id));
        return ResponseEntity.ok(recurringSplits.get(id));
    }

    /** Muda a partir da próxima divisão (campo ausente fica como está; {@code participants} troca a lista toda). */
    @org.springframework.web.bind.annotation.PatchMapping("/{id}")
    public ResponseEntity<PixRecurringSplits.RecurringView> update(@PathVariable UUID id, @RequestBody UpdateRequest request) {
        accessGuard.checkAccount(recurringSplits.accountOf(id));
        PixRecurringSplits.Changes changes = request == null ? null : new PixRecurringSplits.Changes(request.pixKey(),
                request.description(), request.total(), request.includeMe(), request.dayOfMonth(), request.validForDays(),
                request.participants() == null ? null : request.participants().stream()
                        .map(p -> new BillSplitPolicy.Participant(p.name(), p.amount(), p.pixKey())).toList());
        return ResponseEntity.ok(recurringSplits.update(id, changes));
    }

    public record UpdateRequest(String pixKey, String description, BigDecimal total, Boolean includeMe, Integer dayOfMonth,
                                Integer validForDays, List<PixSplitController.ParticipantRequest> participants) {}

    /** Para de gerar (as divisões já geradas continuam). */
    @DeleteMapping("/{id}")
    public ResponseEntity<PixRecurringSplits.RecurringView> stop(@PathVariable UUID id) {
        accessGuard.checkAccount(recurringSplits.accountOf(id));
        return ResponseEntity.ok(recurringSplits.stop(id));
    }

    /**
     * @param dayOfMonth   o dia em que a divisão do mês sai (1 a 28)
     * @param validForDays validade das cobranças de cada mês (1 a 28; nulo = 10)
     */
    public record CreateRequest(UUID accountId, String pixKey, String description, BigDecimal total, Boolean includeMe,
                                Integer dayOfMonth, Integer validForDays,
                                List<PixSplitController.ParticipantRequest> participants) {}
}
