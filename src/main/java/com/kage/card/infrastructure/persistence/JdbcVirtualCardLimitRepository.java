package com.kage.card.infrastructure.persistence;

import com.kage.card.domain.repository.VirtualCardLimitRepository;
import com.kage.shared.domain.valueobject.Money;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.Optional;
import java.util.UUID;

public class JdbcVirtualCardLimitRepository implements VirtualCardLimitRepository {

    private final JdbcTemplate jdbcTemplate;

    public JdbcVirtualCardLimitRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public Optional<Money> find(UUID virtualCardId) {
        return jdbcTemplate.query("SELECT monthly_limit FROM virtual_card_limits WHERE virtual_card_id = ?",
                (rs, n) -> Money.of(rs.getBigDecimal("monthly_limit")), virtualCardId).stream().findFirst();
    }

    @Override
    public void save(UUID virtualCardId, UUID cardId, Money limit, LocalDateTime at) {
        jdbcTemplate.update("""
                        INSERT INTO virtual_card_limits (virtual_card_id, card_id, monthly_limit, updated_at) VALUES (?, ?, ?, ?)
                        ON CONFLICT (virtual_card_id) DO UPDATE SET monthly_limit = EXCLUDED.monthly_limit,
                                                                    updated_at = EXCLUDED.updated_at
                        """,
                virtualCardId, cardId, limit.amount(), Timestamp.valueOf(at));
    }

    @Override
    public boolean delete(UUID virtualCardId) {
        return jdbcTemplate.update("DELETE FROM virtual_card_limits WHERE virtual_card_id = ?", virtualCardId) > 0;
    }
}
