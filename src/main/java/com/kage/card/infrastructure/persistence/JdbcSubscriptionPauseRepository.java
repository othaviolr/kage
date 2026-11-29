package com.kage.card.infrastructure.persistence;

import com.kage.card.domain.repository.SubscriptionPauseRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.sql.Date;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public class JdbcSubscriptionPauseRepository implements SubscriptionPauseRepository {

    private static final String COLUMNS = "id, card_id, merchant_key, virtual_card_id, paused_on, resumes_on, ended_on";

    private static final RowMapper<Pause> MAPPER = (rs, n) -> {
        Date ended = rs.getDate("ended_on");
        return new Pause(rs.getObject("id", UUID.class), rs.getObject("card_id", UUID.class), rs.getString("merchant_key"),
                rs.getObject("virtual_card_id", UUID.class), rs.getDate("paused_on").toLocalDate(),
                rs.getDate("resumes_on").toLocalDate(), ended == null ? null : ended.toLocalDate());
    };

    private final JdbcTemplate jdbcTemplate;

    public JdbcSubscriptionPauseRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public void insert(Pause p, LocalDateTime at) {
        jdbcTemplate.update("INSERT INTO card_subscription_pauses (" + COLUMNS + ", created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                p.id(), p.cardId(), p.merchantKey(), p.virtualCardId(), Date.valueOf(p.pausedOn()),
                Date.valueOf(p.resumesOn()), p.endedOn() == null ? null : Date.valueOf(p.endedOn()), Timestamp.valueOf(at));
    }

    @Override
    public Optional<Pause> findOpen(UUID virtualCardId) {
        return jdbcTemplate.query("SELECT " + COLUMNS + " FROM card_subscription_pauses WHERE virtual_card_id = ? AND ended_on IS NULL",
                MAPPER, virtualCardId).stream().findFirst();
    }

    @Override
    public List<Pause> findByCardId(UUID cardId) {
        return jdbcTemplate.query("SELECT " + COLUMNS + " FROM card_subscription_pauses WHERE card_id = ? ORDER BY paused_on, created_at",
                MAPPER, cardId);
    }

    @Override
    public List<Pause> findOpenEndingBy(LocalDate date) {
        return jdbcTemplate.query("SELECT " + COLUMNS + " FROM card_subscription_pauses WHERE ended_on IS NULL AND resumes_on <= ? "
                + "ORDER BY resumes_on, created_at", MAPPER, Date.valueOf(date));
    }

    @Override
    public void changeUntil(UUID pauseId, LocalDate until) {
        jdbcTemplate.update("UPDATE card_subscription_pauses SET resumes_on = ? WHERE id = ?", Date.valueOf(until), pauseId);
    }

    @Override
    public void end(UUID pauseId, LocalDate endedOn) {
        jdbcTemplate.update("UPDATE card_subscription_pauses SET ended_on = ? WHERE id = ? AND ended_on IS NULL",
                Date.valueOf(endedOn), pauseId);
    }
}
