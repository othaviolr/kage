package com.kage.payment.infrastructure.controller;

import com.kage.payment.application.usecase.PixSplits;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Clock;
import java.time.LocalDate;

/** Operação do backoffice (ADMIN): rodar na hora os avisos de vencimento das contas divididas (?date=). */
@RestController
@RequestMapping("/api/admin/pix-splits")
public class PixSplitAdminController {

    private final PixSplits pixSplits;
    private final com.kage.payment.application.usecase.PixRecurringSplits recurringSplits;
    private final Clock clock;

    public PixSplitAdminController(PixSplits pixSplits,
                                   com.kage.payment.application.usecase.PixRecurringSplits recurringSplits, Clock clock) {
        this.pixSplits = pixSplits;
        this.recurringSplits = recurringSplits;
        this.clock = clock;
    }

    /** Gera na hora as divisões recorrentes cujo dia chegou até {@code date} (sem data = hoje). */
    @PostMapping("/recurring/run")
    public ResponseEntity<com.kage.payment.application.usecase.PixRecurringSplits.RunOutput> runRecurring(
            @RequestParam(required = false) LocalDate date) {
        return ResponseEntity.ok(recurringSplits.runDue(date != null ? date : LocalDate.now(clock)));
    }

    @PostMapping("/reminders/run")
    public ResponseEntity<PixSplits.RunOutput> run(@RequestParam(required = false) LocalDate date) {
        return ResponseEntity.ok(pixSplits.runExpiryReminders(date != null ? date : LocalDate.now(clock)));
    }
}
