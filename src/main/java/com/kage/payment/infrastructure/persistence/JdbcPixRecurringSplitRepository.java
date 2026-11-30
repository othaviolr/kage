package com.kage.payment.infrastructure.persistence;

import com.kage.payment.domain.repository.PixRecurringSplitRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.sql.Date;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public class JdbcPixRecurringSplitRepository implements PixRecurringSplitRepository {

    private static final String COLUMNS = "id, account_id, pix_key, description, total, include_me, day_of_month, "
            + "valid_for_days, next_run_on, created_at, stopped_at, updated_at";

    private static final RowMapper<Recurring> RECURRING = (rs, n) -> new Recurring(
            rs.getObject("id", UUID.class), rs.getObject("account_id", UUID.class), rs.getString("pix_key"),
            rs.getString("description"), rs.getBigDecimal("total"), rs.getBoolean("include_me"),
            rs.getInt("day_of_month"), rs.getInt("valid_for_days"), rs.getDate("next_run_on").toLocalDate(),
            rs.getTimestamp("created_at").toLocalDateTime(), toDateTime(rs.getTimestamp("stopped_at")),
            toDateTime(rs.getTimestamp("updated_at")));

    private final JdbcTemplate jdbcTemplate;

    public JdbcPixRecurringSplitRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    private static LocalDateTime toDateTime(Timestamp t) {
        return t == null ? null : t.toLocalDateTime();
    }

    @Override
    public void insert(Recurring r, List<Participant> participants) {
        jdbcTemplate.update("INSERT INTO pix_recurring_splits (" + COLUMNS + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                r.id(), r.accountId(), r.pixKey(), r.description(), r.total(), r.includeMe(), r.dayOfMonth(),
                r.validForDays(), Date.valueOf(r.nextRunOn()), Timestamp.valueOf(r.createdAt()),
                r.stoppedAt() == null ? null : Timestamp.valueOf(r.stoppedAt()),
                r.updatedAt() == null ? null : Timestamp.valueOf(r.updatedAt()));
        insertParticipants(r.id(), participants);
    }

    @Override
    public void update(Recurring r) {
        jdbcTemplate.update("""
                        UPDATE pix_recurring_splits SET pix_key = ?, description = ?, total = ?, include_me = ?,
                               day_of_month = ?, valid_for_days = ?, next_run_on = ?, updated_at = ?
                        WHERE id = ?
                        """,
                r.pixKey(), r.description(), r.total(), r.includeMe(), r.dayOfMonth(), r.validForDays(),
                Date.valueOf(r.nextRunOn()), r.updatedAt() == null ? null : Timestamp.valueOf(r.updatedAt()), r.id());
    }

    @Override
    public void replaceParticipants(UUID id, List<Participant> participants) {
        jdbcTemplate.update("DELETE FROM pix_recurring_split_participants WHERE recurring_id = ?", id);
        insertParticipants(id, participants);
    }

    private void insertParticipants(UUID id, List<Participant> participants) {
        for (Participant p : participants) {
            jdbcTemplate.update("""
                            INSERT INTO pix_recurring_split_participants (recurring_id, position, name, amount, pix_key)
                            VALUES (?, ?, ?, ?, ?)
                            """,
                    id, p.position(), p.name(), p.amount(), p.pixKey());
        }
    }

    @Override
    public Optional<Recurring> findById(UUID id) {
        return jdbcTemplate.query("SELECT " + COLUMNS + " FROM pix_recurring_splits WHERE id = ?", RECURRING, id)
                .stream().findFirst();
    }

    @Override
    public Optional<Recurring> findByIdForUpdate(UUID id) {
        return jdbcTemplate.query("SELECT " + COLUMNS + " FROM pix_recurring_splits WHERE id = ? FOR UPDATE", RECURRING, id)
                .stream().findFirst();
    }

    @Override
    public List<Recurring> findByAccountId(UUID accountId, int limit) {
        return jdbcTemplate.query("SELECT " + COLUMNS
                + " FROM pix_recurring_splits WHERE account_id = ? ORDER BY created_at DESC LIMIT ?", RECURRING, accountId, limit);
    }

    @Override
    public List<Participant> participantsOf(UUID id) {
        return jdbcTemplate.query("""
                        SELECT position, name, amount, pix_key FROM pix_recurring_split_participants
                        WHERE recurring_id = ? ORDER BY position
                        """,
                (rs, n) -> new Participant(rs.getInt("position"), rs.getString("name"), rs.getBigDecimal("amount"),
                        rs.getString("pix_key")), id);
    }

    @Override
    public List<UUID> findDue(LocalDate date) {
        return jdbcTemplate.queryForList("""
                        SELECT id FROM pix_recurring_splits WHERE stopped_at IS NULL AND next_run_on <= ?
                        ORDER BY next_run_on, created_at
                        """,
                UUID.class, Date.valueOf(date));
    }

    @Override
    public boolean insertRun(UUID id, String period, UUID splitId, String failure, LocalDateTime at) {
        return jdbcTemplate.update("""
                        INSERT INTO pix_recurring_split_runs (recurring_id, period, split_id, failure, created_at)
                        VALUES (?, ?, ?, ?, ?) ON CONFLICT DO NOTHING
                        """,
                id, period, splitId, failure, Timestamp.valueOf(at)) > 0;
    }

    @Override
    public List<Run> runsOf(UUID id) {
        return jdbcTemplate.query("""
                        SELECT period, split_id, failure, created_at FROM pix_recurring_split_runs
                        WHERE recurring_id = ? ORDER BY period DESC
                        """,
                (rs, n) -> new Run(rs.getString("period"), rs.getObject("split_id", UUID.class), rs.getString("failure"),
                        rs.getTimestamp("created_at").toLocalDateTime()), id);
    }

    @Override
    public void scheduleNext(UUID id, LocalDate nextRunOn) {
        jdbcTemplate.update("UPDATE pix_recurring_splits SET next_run_on = ? WHERE id = ?", Date.valueOf(nextRunOn), id);
    }

    @Override
    public void stop(UUID id, LocalDateTime at) {
        jdbcTemplate.update("UPDATE pix_recurring_splits SET stopped_at = ? WHERE id = ?", Timestamp.valueOf(at), id);
    }
}
