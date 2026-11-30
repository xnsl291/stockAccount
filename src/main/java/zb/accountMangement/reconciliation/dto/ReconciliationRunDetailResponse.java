package zb.accountMangement.reconciliation.dto;

import java.util.List;
import zb.accountMangement.reconciliation.model.Mismatch;

/**
 * 실행 요약과 검사별 전체 수, 저장한 불일치 줄
 */
public record ReconciliationRunDetailResponse(ReconciliationRunResponse run, List<CheckTotal> checks, List<Mismatch> mismatches) {

	public record CheckTotal(String checkId, long total) {
	}
}
