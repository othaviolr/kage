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
    private final Clock clock;

    public PixSplitAdminController(PixSplits pixSplits, Clock clock) {
        this.pixSplits = pixSplits;
        this.clock = clock;
    }

    @PostMapping("/reminders/run")
    public ResponseEntity<PixSplits.RunOutput> run(@RequestParam(required = false) LocalDate date) {
        return ResponseEntity.ok(pixSplits.runExpiryReminders(date != null ? date : LocalDate.now(clock)));
    }
}
