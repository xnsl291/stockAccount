package zb.accountMangement.reconciliation.service;

import java.sql.PreparedStatement;
import java.util.ArrayList;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementCreator;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import zb.accountMangement.reconciliation.model.CheckResult;
import zb.accountMangement.reconciliation.model.Mismatch;
import zb.accountMangement.reconciliation.model.ReconciliationCheck;
import zb.accountMangement.reconciliation.model.Subject;

/**
 * 장부가 맞는지 검사함. 값을 고치지 않고, SQL이 실패하면 "불일치 없음"과 섞이지 않게 예외를 그대로 올림
 */
@Service
@RequiredArgsConstructor
public class ReconciliationService {
	private static final int MAX_MISMATCHES_PER_CHECK = 100; // 임시값. 결과를 저장하고 보여 주게 되면 다시 정함

	private final JdbcTemplate jdbcTemplate;

	// 검사 하나는 SQL 한 문장이라 그 안에서는 늘 한 시점을 봄. 검사끼리도 같은 시점을 보게 해 결과 전체가 한 순간의 장부를 가리키게 함.
	// 부르는 쪽 트랜잭션에 끼면 그쪽 격리 수준과 이미 고정된 옛 스냅샷을 쓰게 되어 항상 새로 엶
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ, propagation = Propagation.REQUIRES_NEW)
	public List<CheckResult> findMismatches() {
		return ReconciliationChecks.ALL.stream().map(this::run).toList();
	}

	private CheckResult run(ReconciliationCheck check) {
		// 전체 수는 DB가 세고 줄은 상한까지만 받아, 거래마다 어긋나도 메모리를 다 쓰지 않음
		PreparedStatementCreator limited = connection -> {
			PreparedStatement statement = connection.prepareStatement("SELECT c.*, COUNT(*) OVER () AS total FROM (" + check.sql()
					+ ") c ORDER BY account_id, subject_id, field, subject_kind, expected, actual");
			statement.setMaxRows(MAX_MISMATCHES_PER_CHECK);
			return statement;
		};
		return jdbcTemplate.query(limited, rs -> {
			long total = 0;
			List<Mismatch> mismatches = new ArrayList<>();
			while (rs.next()) {
				total = rs.getLong("total");
				Subject subject = new Subject(Subject.Kind.valueOf(rs.getString("subject_kind")), rs.getObject("subject_id", Long.class));
				mismatches.add(new Mismatch(check.id(), rs.getObject("account_id", Long.class), subject, rs.getString("field"),
						rs.getBigDecimal("expected"), rs.getBigDecimal("actual")));
			}
			return new CheckResult(check.id(), total, mismatches);
		});
	}
}
