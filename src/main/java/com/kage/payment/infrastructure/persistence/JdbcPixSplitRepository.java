package com.kage.payment.infrastructure.persistence;

import com.kage.payment.domain.repository.PixSplitRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public class JdbcPixSplitRepository implements PixSplitRepository {

    private static final String COLUMNS =
            "id, account_id, pix_key, description, total, owner_amount, created_at, cancelled_at, completed_at, expires_at, "
                    + "expiry_reminded_at";

    private static final RowMapper<Split> SPLIT = (rs, n) -> new Split(rs.getObject("id", UUID.class),
            rs.getObject("account_id", UUID.class), rs.getString("pix_key"), rs.getString("description"),
            rs.getBigDecimal("total"), rs.getBigDecimal("owner_amount"), rs.getTimestamp("created_at").toLocalDateTime(),
            time(rs.getTimestamp("cancelled_at")), time(rs.getTimestamp("completed_at")), time(rs.getTimestamp("expires_at")),
            time(rs.getTimestamp("expiry_reminded_at")));

    private static final RowMapper<Part> PART = (rs, n) -> new Part(rs.getObject("split_id", UUID.class),
            rs.getInt("position"), rs.getString("name"), rs.getBigDecimal("amount"), rs.getObject("charge_id", UUID.class),
            time(rs.getTimestamp("reminded_at")), rs.getObject("debtor_account_id", UUID.class),
            time(rs.getTimestamp("declined_at")), rs.getString("decline_reason"), rs.getString("resolution"),
            (Integer) rs.getObject("reassigned_to", Integer.class));
    private static final String PART_COLUMNS = "p.split_id, p.position, p.name, p.amount, p.charge_id, p.reminded_at, "
            + "p.debtor_account_id, p.declined_at, p.decline_reason, p.resolution, p.reassigned_to";

    private final JdbcTemplate jdbcTemplate;

    public JdbcPixSplitRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public void insert(Split s, List<Part> parts) {
        jdbcTemplate.update("INSERT INTO pix_splits (" + COLUMNS + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                s.id(), s.accountId(), s.pixKey(), s.description(), s.total(), s.ownerAmount(),
                Timestamp.valueOf(s.createdAt()), ts(s.cancelledAt()), ts(s.completedAt()), ts(s.expiresAt()),
                ts(s.expiryRemindedAt()));
        for (Part p : parts) {
            jdbcTemplate.update("INSERT INTO pix_split_parts (split_id, position, name, amount, charge_id, debtor_account_id) "
                    + "VALUES (?, ?, ?, ?, ?, ?)", p.splitId(), p.position(), p.name(), p.amount(), p.chargeId(), p.debtorAccountId());
        }
    }

    @Override
    public Optional<Split> findById(UUID id) {
        return jdbcTemplate.query("SELECT " + COLUMNS + " FROM pix_splits WHERE id = ?", SPLIT, id).stream().findFirst();
    }

    @Override
    public Optional<Split> findByIdForUpdate(UUID id) {
        return jdbcTemplate.query("SELECT " + COLUMNS + " FROM pix_splits WHERE id = ? FOR UPDATE", SPLIT, id).stream()
                .findFirst();
    }

    @Override
    public List<Split> findByAccountId(UUID accountId, int limit) {
        return jdbcTemplate.query("SELECT " + COLUMNS + " FROM pix_splits WHERE account_id = ? "
                + "ORDER BY created_at DESC, id LIMIT ?", SPLIT, accountId, limit);
    }

    @Override
    public List<Part> partsOf(UUID splitId) {
        return jdbcTemplate.query("SELECT " + PART_COLUMNS + " FROM pix_split_parts p WHERE p.split_id = ? ORDER BY p.position",
                PART, splitId);
    }

    @Override
    public List<Part> findByDebtor(UUID debtorAccountId, int limit) {
        return jdbcTemplate.query("SELECT " + PART_COLUMNS + " FROM pix_split_parts p JOIN pix_splits s ON s.id = p.split_id "
                + "WHERE p.debtor_account_id = ? ORDER BY s.created_at DESC, s.id, p.position LIMIT ?", PART, debtorAccountId, limit);
    }

    @Override
    public Optional<UUID> splitOfCharge(UUID chargeId) {
        return jdbcTemplate.queryForList("SELECT split_id FROM pix_split_parts WHERE charge_id = ?", UUID.class, chargeId)
                .stream().findFirst();
    }

    @Override
    public void cancel(UUID id, LocalDateTime at) {
        jdbcTemplate.update("UPDATE pix_splits SET cancelled_at = ? WHERE id = ?", Timestamp.valueOf(at), id);
    }

    @Override
    public boolean markCompleted(UUID id, LocalDateTime at) {
        return jdbcTemplate.update("UPDATE pix_splits SET completed_at = ? WHERE id = ? AND completed_at IS NULL",
                Timestamp.valueOf(at), id) > 0;
    }

    @Override
    public void insertPart(Part p) {
        jdbcTemplate.update("INSERT INTO pix_split_parts (split_id, position, name, amount, charge_id, debtor_account_id) "
                + "VALUES (?, ?, ?, ?, ?, ?)", p.splitId(), p.position(), p.name(), p.amount(), p.chargeId(), p.debtorAccountId());
    }

    @Override
    public boolean markPartResolved(UUID splitId, int position, String resolution, Integer reassignedTo, LocalDateTime at) {
        return jdbcTemplate.update("UPDATE pix_split_parts SET resolution = ?, reassigned_to = ?, resolved_at = ? "
                + "WHERE split_id = ? AND position = ? AND resolution IS NULL", resolution, reassignedTo, Timestamp.valueOf(at),
                splitId, position) > 0;
    }

    @Override
    public void addToOwnerAmount(UUID splitId, java.math.BigDecimal amount) {
        jdbcTemplate.update("UPDATE pix_splits SET owner_amount = COALESCE(owner_amount, 0) + ? WHERE id = ?", amount, splitId);
    }

    @Override
    public void reopen(UUID splitId) {
        jdbcTemplate.update("UPDATE pix_splits SET completed_at = NULL WHERE id = ?", splitId);
    }

    @Override
    public boolean markPartDeclined(UUID splitId, int position, String reason, LocalDateTime at) {
        return jdbcTemplate.update("UPDATE pix_split_parts SET declined_at = ?, decline_reason = ? "
                + "WHERE split_id = ? AND position = ? AND declined_at IS NULL", Timestamp.valueOf(at), reason, splitId, position) > 0;
    }

    @Override
    public void markPartsReminded(UUID splitId, List<Integer> positions, LocalDateTime at) {
        for (Integer position : positions) {
            jdbcTemplate.update("UPDATE pix_split_parts SET reminded_at = ? WHERE split_id = ? AND position = ?",
                    Timestamp.valueOf(at), splitId, position);
        }
    }

    @Override
    public List<Split> findExpiringBetween(LocalDateTime from, LocalDateTime to) {
        return jdbcTemplate.query("SELECT " + COLUMNS + " FROM pix_splits WHERE cancelled_at IS NULL AND completed_at IS NULL "
                + "AND expiry_reminded_at IS NULL AND expires_at >= ? AND expires_at < ? ORDER BY expires_at, id",
                SPLIT, Timestamp.valueOf(from), Timestamp.valueOf(to));
    }

    @Override
    public boolean markExpiryReminded(UUID id, LocalDateTime at) {
        return jdbcTemplate.update("UPDATE pix_splits SET expiry_reminded_at = ? WHERE id = ? AND expiry_reminded_at IS NULL",
                Timestamp.valueOf(at), id) > 0;
    }

    private static Timestamp ts(LocalDateTime at) {
        return at == null ? null : Timestamp.valueOf(at);
    }

    private static LocalDateTime time(Timestamp ts) {
        return ts == null ? null : ts.toLocalDateTime();
    }
}
