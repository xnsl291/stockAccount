package zb.accountMangement.reconciliation.dto;

import java.time.LocalDateTime;

/**
 * 대사 실행 한 번의 요약. 실패한 실행은 검사 수와 불일치 수가 null이고 오류 메시지만 있음
 *
 * @param mismatchCount 검사별 전체 수의 합. 저장한 불일치 줄은 검사마다 일부일 수 있어 그 줄 수와 다를 수 있음
 */
public record ReconciliationRunResponse(long id, long requestedBy, Status status, LocalDateTime startedAt, LocalDateTime finishedAt,
		Integer checkCount, Long mismatchCount, String errorMessage) {

	public enum Status {
		SUCCESS, FAILED
	}
}
