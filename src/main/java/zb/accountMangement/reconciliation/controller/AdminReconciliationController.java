package zb.accountMangement.reconciliation.controller;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import zb.accountMangement.reconciliation.dto.ReconciliationRunDetailResponse;
import zb.accountMangement.reconciliation.dto.ReconciliationRunResponse;
import zb.accountMangement.reconciliation.service.ReconciliationRunService;

/**
 * 관리자가 장부 대사를 돌리고 지난 결과를 봄
 */
@RestController
@RequiredArgsConstructor
@Validated
@RequestMapping("/admin/reconciliations")
public class AdminReconciliationController {
	private final ReconciliationRunService reconciliationRunService;

	/**
	 * 돌린 결과를 저장하고, 저장한 그대로 돌려줌
	 */
	@PostMapping
	public ResponseEntity<ReconciliationRunDetailResponse> run(@AuthenticationPrincipal Long loginMemberId) {
		return ResponseEntity.ok(reconciliationRunService.run(loginMemberId));
	}

	/**
	 * 최근 실행 순
	 */
	@GetMapping
	public ResponseEntity<Page<ReconciliationRunResponse>> getRuns(
			@RequestParam(defaultValue = "0") @Min(0) int page,
			@RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
		return ResponseEntity.ok(reconciliationRunService.getRuns(page, size));
	}

	@GetMapping("/{run_id}")
	public ResponseEntity<ReconciliationRunDetailResponse> getRun(@PathVariable("run_id") Long runId) {
		return ResponseEntity.ok(reconciliationRunService.getRun(runId));
	}
}
