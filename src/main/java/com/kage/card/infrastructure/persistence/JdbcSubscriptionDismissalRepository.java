package com.kage.card.infrastructure.persistence;

import com.kage.card.domain.repository.SubscriptionDismissalRepository;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

public class JdbcSubscriptionDismissalRepository implements SubscriptionDismissalRepository {

    private final JdbcTemplate jdbcTemplate;

    public JdbcSubscriptionDismissalRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public Set<String> findByCardId(UUID cardId) {
        return new HashSet<>(jdbcTemplate.queryForList(
                "SELECT merchant_key FROM card_subscription_dismissals WHERE card_id = ?", String.class, cardId));
    }

    @Override
    public boolean isDismissed(UUID cardId, String merchantKey) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM card_subscription_dismissals WHERE card_id = ? AND merchant_key = ?",
                Integer.class, cardId, merchantKey);
        return count != null && count > 0;
    }

    @Override
    public boolean dismiss(UUID cardId, String merchantKey, LocalDateTime at) {
        return jdbcTemplate.update("""
                        INSERT INTO card_subscription_dismissals (card_id, merchant_key, dismissed_at) VALUES (?, ?, ?)
                        ON CONFLICT DO NOTHING
                        """,
                cardId, merchantKey, Timestamp.valueOf(at)) > 0;
    }

    @Override
    public boolean restore(UUID cardId, String merchantKey) {
        return jdbcTemplate.update("DELETE FROM card_subscription_dismissals WHERE card_id = ? AND merchant_key = ?",
                cardId, merchantKey) > 0;
    }

    @Override
    public java.util.Map<String, String> namesOf(UUID cardId) {
        java.util.Map<String, String> names = new java.util.HashMap<>();
        jdbcTemplate.query("SELECT merchant_key, name FROM card_subscription_names WHERE card_id = ?",
                rs -> {
                    names.put(rs.getString("merchant_key"), rs.getString("name"));
                }, cardId);
        return names;
    }

    @Override
    public void rename(UUID cardId, String merchantKey, String name, LocalDateTime at) {
        jdbcTemplate.update("""
                        INSERT INTO card_subscription_names (card_id, merchant_key, name, updated_at) VALUES (?, ?, ?, ?)
                        ON CONFLICT (card_id, merchant_key) DO UPDATE SET name = EXCLUDED.name, updated_at = EXCLUDED.updated_at
                        """,
                cardId, merchantKey, name, Timestamp.valueOf(at));
    }

    @Override
    public boolean clearName(UUID cardId, String merchantKey) {
        return jdbcTemplate.update("DELETE FROM card_subscription_names WHERE card_id = ? AND merchant_key = ?",
                cardId, merchantKey) > 0;
    }

    @Override
    public boolean markReminded(UUID cardId, String merchantKey, java.time.LocalDate chargeDate, LocalDateTime at) {
        return jdbcTemplate.update("""
                        INSERT INTO card_subscription_reminders (card_id, merchant_key, charge_date, reminded_at)
                        VALUES (?, ?, ?, ?) ON CONFLICT DO NOTHING
                        """,
                cardId, merchantKey, java.sql.Date.valueOf(chargeDate), Timestamp.valueOf(at)) > 0;
    }

    @Override
    public java.util.Optional<java.math.BigDecimal> capOf(UUID cardId) {
        return jdbcTemplate.queryForList("SELECT amount FROM card_subscription_caps WHERE card_id = ?",
                java.math.BigDecimal.class, cardId).stream().findFirst();
    }

    @Override
    public void saveCap(UUID cardId, java.math.BigDecimal amount, LocalDateTime at) {
        jdbcTemplate.update("""
                        INSERT INTO card_subscription_caps (card_id, amount, updated_at) VALUES (?, ?, ?)
                        ON CONFLICT (card_id) DO UPDATE SET amount = EXCLUDED.amount, updated_at = EXCLUDED.updated_at
                        """,
                cardId, amount, Timestamp.valueOf(at));
    }

    @Override
    public boolean deleteCap(UUID cardId) {
        return jdbcTemplate.update("DELETE FROM card_subscription_caps WHERE card_id = ?", cardId) > 0;
    }
}
