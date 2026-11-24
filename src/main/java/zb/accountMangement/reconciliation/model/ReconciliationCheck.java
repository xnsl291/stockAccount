package zb.accountMangement.reconciliation.model;

/**
 * 검사 하나. SQL은 어긋난 줄만 account_id, expected, actual 세 칸으로 돌려줌
 */
public record ReconciliationCheck(String id, String sql) {
}
