package zb.accountMangement.reconciliation.model;

import java.math.BigDecimal;

/**
 * @param accountId 계좌 하나로 좁힐 수 없는 검사(전체 합, 가리키는 거래가 없는 시스템 기록)는 null
 */
public record Mismatch(String checkId, Long accountId, BigDecimal expected, BigDecimal actual) {
}
