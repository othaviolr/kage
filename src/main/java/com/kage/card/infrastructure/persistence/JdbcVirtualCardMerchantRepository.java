package com.kage.card.infrastructure.persistence;

import com.kage.card.domain.repository.VirtualCardMerchantRepository;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

public class JdbcVirtualCardMerchantRepository implements VirtualCardMerchantRepository {

    private final JdbcTemplate jdbcTemplate;

    public JdbcVirtualCardMerchantRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public void insert(UUID virtualCardId, UUID cardId, Merchant merchant, LocalDateTime at) {
        jdbcTemplate.update("""
                        INSERT INTO virtual_card_merchants (virtual_card_id, card_id, merchant_key, merchant_name, created_at)
                        VALUES (?, ?, ?, ?, ?)
                        """,
                virtualCardId, cardId, merchant.merchantKey(), merchant.merchantName(), Timestamp.valueOf(at));
    }

    @Override
    public Optional<Merchant> find(UUID virtualCardId) {
        return jdbcTemplate.query("SELECT merchant_key, merchant_name FROM virtual_card_merchants WHERE virtual_card_id = ?",
                (rs, n) -> new Merchant(rs.getString("merchant_key"), rs.getString("merchant_name")), virtualCardId)
                .stream().findFirst();
    }

    @Override
    public void rename(UUID virtualCardId, String merchantName) {
        jdbcTemplate.update("UPDATE virtual_card_merchants SET merchant_name = ? WHERE virtual_card_id = ?",
                merchantName, virtualCardId);
    }

    @Override
    public Map<UUID, Merchant> findByCardId(UUID cardId) {
        Map<UUID, Merchant> merchants = new HashMap<>();
        jdbcTemplate.query("SELECT virtual_card_id, merchant_key, merchant_name FROM virtual_card_merchants WHERE card_id = ?",
                rs -> {
                    merchants.put(rs.getObject("virtual_card_id", UUID.class),
                            new Merchant(rs.getString("merchant_key"), rs.getString("merchant_name")));
                }, cardId);
        return merchants;
    }
}
