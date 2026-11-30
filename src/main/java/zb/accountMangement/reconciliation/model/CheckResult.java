package zb.accountMangement.reconciliation.model;

import java.util.List;

/**
 * @param total 어긋난 것 전체 수. mismatches는 그중 앞의 일부일 수 있음
 */
public record CheckResult(String checkId, long total, List<Mismatch> mismatches) {
}
