package zb.accountMangement.reconciliation.service;

import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import zb.accountMangement.reconciliation.model.Mismatch;
import zb.accountMangement.reconciliation.model.ReconciliationCheck;

/**
 * 장부가 맞는지 검사함. 값을 고치지 않고, SQL이 실패하면 "불일치 없음"과 섞이지 않게 예외를 그대로 올림
 */
@Service
@RequiredArgsConstructor
public class ReconciliationService {
	private final JdbcTemplate jdbcTemplate;

	public List<Mismatch> findMismatches() {
		return ReconciliationChecks.ALL.stream().flatMap(check -> run(check).stream()).toList();
	}

	private List<Mismatch> run(ReconciliationCheck check) {
		return jdbcTemplate.query(check.sql(), (rs, rowNum) -> new Mismatch(check.id(),
				rs.getObject("account_id", Long.class), rs.getBigDecimal("expected"), rs.getBigDecimal("actual")));
	}
}
