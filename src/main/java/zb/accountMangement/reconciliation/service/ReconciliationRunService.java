package zb.accountMangement.reconciliation.service;

import java.time.LocalDateTime;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import zb.accountMangement.common.exception.CustomException;
import zb.accountMangement.common.type.ErrorCode;
import zb.accountMangement.reconciliation.dto.ReconciliationRunDetailResponse;
import zb.accountMangement.reconciliation.dto.ReconciliationRunResponse;
import zb.accountMangement.reconciliation.model.CheckResult;
import zb.accountMangement.reconciliation.repository.ReconciliationRunRepository;

/**
 * 대사를 돌려 결과를 남기고, 남긴 결과를 보여 줌
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ReconciliationRunService {
	private static final int MAX_ERROR_MESSAGE_LENGTH = 1000; // reconciliation_run.error_message 칸 길이

	private final ReconciliationService reconciliationService;
	private final ReconciliationRunRepository runRepository;

	// 트랜잭션을 걸지 않음. 걸면 검사가 도는 내내 쓰기 트랜잭션과 연결을 하나 더 붙잡게 되므로, 검사의 읽기 전용 트랜잭션이 닫힌 뒤 저장만 따로 묶음
	public ReconciliationRunDetailResponse run(long requestedBy) {
		LocalDateTime startedAt = LocalDateTime.now();
		long runId;
		try {
			List<CheckResult> results = reconciliationService.findMismatches();
			runId = runRepository.insertSucceeded(requestedBy, startedAt, LocalDateTime.now(), results);
		} catch (RuntimeException e) {
			// 검사든 결과 저장이든 실패하면 "돌지 않음"과 구분되게 실패한 실행을 남김.
			// 실패 기록을 남기다 다시 실패해도 원래 원인은 남도록 먼저 로그를 씀
			log.error("대사 실행 실패", e);
			long failedRunId = runRepository.insertFailed(requestedBy, startedAt, LocalDateTime.now(), errorMessageOf(e));
			log.error("실패한 대사를 실행 {}로 남김", failedRunId);
			throw new CustomException(ErrorCode.RECONCILIATION_FAILED);
		}
		return getRun(runId);
	}

	public Page<ReconciliationRunResponse> getRuns(int page, int size) {
		return runRepository.findRuns(PageRequest.of(page, size));
	}

	public ReconciliationRunDetailResponse getRun(long runId) {
		ReconciliationRunResponse run = runRepository.findRun(runId)
				.orElseThrow(() -> new CustomException(ErrorCode.RECONCILIATION_RUN_NOT_EXIST));
		return new ReconciliationRunDetailResponse(run, runRepository.findChecks(runId), runRepository.findMismatches(runId));
	}

	// 바깥 예외의 메시지는 검사 SQL 전체를 담아 칸을 넘기므로, 원인을 바로 말하는 가장 안쪽 메시지를 남김
	private static String errorMessageOf(RuntimeException e) {
		Throwable cause = NestedExceptionUtils.getMostSpecificCause(e);
		String message = cause.getMessage() == null ? cause.getClass().getName() : cause.getMessage();
		return message.length() > MAX_ERROR_MESSAGE_LENGTH ? message.substring(0, MAX_ERROR_MESSAGE_LENGTH) : message;
	}
}
