package com.kage.payment.infrastructure.controller;

import com.kage.auth.infrastructure.security.AccessGuard;
import com.kage.payment.application.usecase.PixCopyPaste;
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
    private final PixCopyPaste pixCopyPaste;

    public PixSplitController(PixSplits pixSplits, AccessGuard accessGuard, PixCopyPaste pixCopyPaste) {
        this.pixSplits = pixSplits;
        this.accessGuard = accessGuard;
        this.pixCopyPaste = pixCopyPaste;
    }

    @PostMapping
    public ResponseEntity<PixSplits.SplitView> create(@RequestBody CreateRequest request) {
        accessGuard.checkAccount(request.accountId());
        List<BillSplitPolicy.Participant> participants = request.participants() == null ? List.of()
                : request.participants().stream().map(p -> new BillSplitPolicy.Participant(p.name(), p.amount(), p.pixKey())).toList();
        return ResponseEntity.status(HttpStatus.CREATED).body(pixSplits.create(request.accountId(), request.pixKey(),
                request.description(), request.total(), request.includeMe(), request.validForDays(), participants));
    }

    @GetMapping
    public ResponseEntity<List<PixSplits.SplitView>> list(@RequestParam UUID accountId) {
        accessGuard.checkAccount(accountId);
        return ResponseEntity.ok(pixSplits.list(accountId));
    }

    /** As partes que essa conta deve em divisões de outros clientes Kage (o copia e cola de cada uma). */
    @GetMapping("/requests")
    public ResponseEntity<List<PixSplits.Request>> requests(@RequestParam UUID accountId) {
        accessGuard.checkAccount(accountId);
        return ResponseEntity.ok(pixSplits.requestsOf(accountId));
    }

    /** Quem deve paga a sua parte com um toque: o PIX sai da conta dele pelo copia e cola da parte. */
    @PostMapping("/{splitId}/parts/{position}/pay")
    public ResponseEntity<PixCopyPaste.Paid> pay(@PathVariable UUID splitId, @PathVariable int position,
                                                 @RequestBody PayRequest request) {
        UUID accountId = request == null ? null : request.accountId();
        if (accountId == null) throw new com.kage.shared.domain.exception.ValidationException("Informe a conta que paga (accountId)");
        accessGuard.checkAccount(accountId);
        String code = pixSplits.codeToPay(splitId, position, accountId);
        return ResponseEntity.status(HttpStatus.CREATED).body(pixCopyPaste.pay(accountId, code, null, null));
    }

    public record PayRequest(UUID accountId) {}

    /** "Não é comigo": quem deve recusa a parte; a cobrança dela é cancelada e quem organizou é avisado. */
    @PostMapping("/{splitId}/parts/{position}/decline")
    public ResponseEntity<PixSplits.Request> decline(@PathVariable UUID splitId, @PathVariable int position,
                                                     @RequestBody DeclineRequest request) {
        UUID accountId = request == null ? null : request.accountId();
        if (accountId == null) throw new com.kage.shared.domain.exception.ValidationException("Informe a conta que recusa (accountId)");
        accessGuard.checkAccount(accountId);
        return ResponseEntity.ok(pixSplits.decline(splitId, position, accountId, request.reason()));
    }

    /** Quem organizou repassa a parte recusada a outra pessoa (nome e/ou chave PIX de um cliente Kage). */
    @PostMapping("/{splitId}/parts/{position}/reassign")
    public ResponseEntity<PixSplits.SplitView> reassign(@PathVariable UUID splitId, @PathVariable int position,
                                                        @RequestBody ReassignRequest request) {
        accessGuard.checkAccount(pixSplits.accountOf(splitId));
        return ResponseEntity.ok(pixSplits.reassign(splitId, position, request == null ? null : request.name(),
                request == null ? null : request.pixKey()));
    }

    /** O valor é o da parte recusada; sem nome, vale o do cadastro de quem tem a chave. */
    public record ReassignRequest(String name, String pixKey) {}

    /** Quem organizou fica com a parte recusada (soma na parte dele). */
    @PostMapping("/{splitId}/parts/{position}/absorb")
    public ResponseEntity<PixSplits.SplitView> absorb(@PathVariable UUID splitId, @PathVariable int position) {
        accessGuard.checkAccount(pixSplits.accountOf(splitId));
        return ResponseEntity.ok(pixSplits.absorb(splitId, position));
    }

    /** @param reason opcional, até 100 caracteres (vai no aviso a quem organizou) */
    public record DeclineRequest(UUID accountId, String reason) {}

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

    /**
     * @param amount nulo = parte igual do que sobra
     * @param pixKey chave PIX de um cliente Kage: ele recebe o pedido no app (o nome, se faltar, é o dele)
     */
    public record ParticipantRequest(String name, BigDecimal amount, String pixKey) {}
}
