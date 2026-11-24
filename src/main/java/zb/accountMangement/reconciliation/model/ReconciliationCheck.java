package zb.accountMangement.reconciliation.model;

/**
 * 검사 하나. SQL은 어긋난 값마다 한 줄씩 account_id, subject_kind, subject_id, field, expected, actual 칸으로 돌려줌
 */
public record ReconciliationCheck(String id, String sql) {
}
