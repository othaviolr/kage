package com.kage.card.infrastructure.controller;

import com.kage.card.application.usecase.CardSubscriptions;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Clock;
import java.time.LocalDate;

/**
 * Operação do backoffice (ADMIN): rodar os lembretes de assinatura na hora — reprocessar um dia, ou
 * simular uma data (?date=2036-04-12) para ver o lembrete da cobrança que vem aí.
 */
@RestController
@RequestMapping("/api/admin/card-subscriptions")
public class SubscriptionReminderAdminController {

    private final CardSubscriptions cardSubscriptions;
    private final Clock clock;

    public SubscriptionReminderAdminController(CardSubscriptions cardSubscriptions, Clock clock) {
        this.cardSubscriptions = cardSubscriptions;
        this.clock = clock;
    }

    @PostMapping("/reminders/run")
    public ResponseEntity<CardSubscriptions.RunOutput> run(@RequestParam(required = false) LocalDate date) {
        return ResponseEntity.ok(cardSubscriptions.runReminders(date != null ? date : LocalDate.now(clock)));
    }

    /** Termina as pausas que acabam até o dia (?date=, padrão hoje): os virtuais voltam a aceitar cobranças. */
    @PostMapping("/pauses/run")
    public ResponseEntity<CardSubscriptions.PauseRunOutput> runPauses(@RequestParam(required = false) LocalDate date) {
        return ResponseEntity.ok(cardSubscriptions.runPauseEnds(date != null ? date : LocalDate.now(clock)));
    }
}
