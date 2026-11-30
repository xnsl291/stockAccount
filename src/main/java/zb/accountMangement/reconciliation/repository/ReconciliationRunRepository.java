package zb.accountMangement.reconciliation.repository;

import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.Types;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import zb.accountMangement.reconciliation.dto.ReconciliationRunDetailResponse.CheckTotal;
import zb.accountMangement.reconciliation.dto.ReconciliationRunResponse;
import zb.accountMangement.reconciliation.dto.ReconciliationRunResponse.Status;
import zb.accountMangement.reconciliation.model.CheckResult;
import zb.accountMangement.reconciliation.model.Mismatch;
import zb.accountMangement.reconciliation.model.Subject;

/**
 * 대사 결과를 대사 모듈의 테이블에만 쓰고 읽음
 */
@Repository
@RequiredArgsConstructor
public class ReconciliationRunRepository {
	private static final int BATCH_SIZE = 500;
	private static final String RUN_COLUMNS =
			"select id, requested_by, status, started_at, finished_at, check_count, mismatch_count, error_message from reconciliation_run";
	private static final RowMapper<ReconciliationRunResponse> RUN_MAPPER = (rs, rowNum) -> new ReconciliationRunResponse(
			rs.getLong("id"), rs.getLong("requested_by"), Status.valueOf(rs.getString("status")),
			rs.getObject("started_at", LocalDateTime.class), rs.getObject("finished_at", LocalDateTime.class),
			rs.getObject("check_count", Integer.class), rs.getObject("mismatch_count", Long.class), rs.getString("error_message"));

	private final JdbcTemplate jdbcTemplate;

	@Transactional
	public long insertSucceeded(long requestedBy, LocalDateTime startedAt, LocalDateTime finishedAt, List<CheckResult> results) {
		long mismatchCount = results.stream().mapToLong(CheckResult::total).sum();
		long runId = insertRun(requestedBy, startedAt, finishedAt, Status.SUCCESS, results.size(), mismatchCount, null);
		jdbcTemplate.batchUpdate("insert into reconciliation_check_result (run_id, check_id, total) values (?, ?, ?)",
				results, BATCH_SIZE, (statement, result) -> {
					statement.setLong(1, runId);
					statement.setString(2, result.checkId());
					statement.setLong(3, result.total());
				});
		List<Mismatch> mismatches = results.stream().flatMap(result -> result.mismatches().stream()).toList();
		jdbcTemplate.batchUpdate("insert into reconciliation_mismatch"
						+ " (run_id, check_id, account_id, subject_kind, subject_id, field, expected, actual) values (?, ?, ?, ?, ?, ?, ?, ?)",
				mismatches, BATCH_SIZE, (statement, mismatch) -> {
					statement.setLong(1, runId);
					statement.setString(2, mismatch.checkId());
					statement.setObject(3, mismatch.accountId(), Types.BIGINT);
					statement.setString(4, mismatch.subject().kind().name());
					statement.setObject(5, mismatch.subject().id(), Types.BIGINT);
					statement.setString(6, mismatch.field());
					statement.setBigDecimal(7, mismatch.expected());
					statement.setBigDecimal(8, mismatch.actual());
				});
		return runId;
	}

	public long insertFailed(long requestedBy, LocalDateTime startedAt, LocalDateTime finishedAt, String errorMessage) {
		return insertRun(requestedBy, startedAt, finishedAt, Status.FAILED, null, null, errorMessage);
	}

	public Optional<ReconciliationRunResponse> findRun(long runId) {
		return jdbcTemplate.query(RUN_COLUMNS + " where id = ?", RUN_MAPPER, runId).stream().findFirst();
	}

	/**
	 * 최근 실행 순
	 */
	public Page<ReconciliationRunResponse> findRuns(Pageable pageable) {
		List<ReconciliationRunResponse> content = jdbcTemplate.query(RUN_COLUMNS + " order by id desc limit ? offset ?", RUN_MAPPER,
				pageable.getPageSize(), pageable.getOffset());
		long total = Objects.requireNonNull(jdbcTemplate.queryForObject("select count(*) from reconciliation_run", Long.class));
		return new PageImpl<>(content, pageable, total);
	}

	// 검사 번호를 글자 순으로 늘어놓으면 R-10이 R-2보다 앞에 오므로 길이부터 봄
	public List<CheckTotal> findChecks(long runId) {
		return jdbcTemplate.query("select check_id, total from reconciliation_check_result where run_id = ?"
						+ " order by char_length(check_id), check_id",
				(rs, rowNum) -> new CheckTotal(rs.getString("check_id"), rs.getLong("total")), runId);
	}

	/**
	 * 검사 순서, 그 안에서는 검사가 돌려준 순서
	 */
	public List<Mismatch> findMismatches(long runId) {
		return jdbcTemplate.query("select check_id, account_id, subject_kind, subject_id, field, expected, actual"
						+ " from reconciliation_mismatch where run_id = ? order by id",
				(rs, rowNum) -> new Mismatch(rs.getString("check_id"), rs.getObject("account_id", Long.class),
						new Subject(Subject.Kind.valueOf(rs.getString("subject_kind")), rs.getObject("subject_id", Long.class)),
						rs.getString("field"), rs.getBigDecimal("expected"), rs.getBigDecimal("actual")), runId);
	}

	private long insertRun(long requestedBy, LocalDateTime startedAt, LocalDateTime finishedAt, Status status,
			Integer checkCount, Long mismatchCount, String errorMessage) {
		KeyHolder keyHolder = new GeneratedKeyHolder();
		jdbcTemplate.update(connection -> {
			PreparedStatement statement = connection.prepareStatement("insert into reconciliation_run"
					+ " (requested_by, started_at, finished_at, status, check_count, mismatch_count, error_message) values (?, ?, ?, ?, ?, ?, ?)",
					Statement.RETURN_GENERATED_KEYS);
			statement.setLong(1, requestedBy);
			statement.setObject(2, startedAt);
			statement.setObject(3, finishedAt);
			statement.setString(4, status.name());
			statement.setObject(5, checkCount, Types.INTEGER);
			statement.setObject(6, mismatchCount, Types.BIGINT);
			statement.setString(7, errorMessage);
			return statement;
		}, keyHolder);
		return Objects.requireNonNull(keyHolder.getKey()).longValue();
	}
}
