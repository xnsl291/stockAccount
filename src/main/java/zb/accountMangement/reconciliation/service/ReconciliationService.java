package zb.accountMangement.reconciliation.service;

import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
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
	private final JdbcTemplate jdbcTemplate;

	// 검사마다 다른 시점을 읽으면 도중에 커밋된 거래 때문에 멀쩡한 장부가 어긋나 보임.
	// 부르는 쪽 트랜잭션에 끼면 그쪽 격리 수준과 이미 고정된 옛 스냅샷을 쓰게 되어 항상 새로 엶
	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ, propagation = Propagation.REQUIRES_NEW)
	public List<CheckResult> findMismatches() {
		return ReconciliationChecks.ALL.stream().map(this::run).toList();
	}

	private CheckResult run(ReconciliationCheck check) {
		List<Mismatch> mismatches = jdbcTemplate.query(check.sql(), (rs, rowNum) -> new Mismatch(check.id(),
				rs.getObject("account_id", Long.class),
				new Subject(Subject.Kind.valueOf(rs.getString("subject_kind")), rs.getObject("subject_id", Long.class)), rs.getString("field"),
				rs.getBigDecimal("expected"), rs.getBigDecimal("actual")));
		return new CheckResult(check.id(), mismatches.size(), mismatches);
	}
}
