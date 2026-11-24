package zb.accountMangement.reconciliation.model;

import java.math.BigDecimal;

/**
 * 값 하나가 어긋난 것. 기대값과 실제값은 항상 field가 가리키는 같은 값이고, 범위를 벗어난 값이면 기대값은 어긴 한도
 *
 * @param accountId 계좌 하나로 좁힐 수 없는 검사(전체 합, 가리키는 거래가 없는 시스템 기록)는 null
 * @param field 견준 값. 칸 이름이거나, _rows로 끝나면 줄 수
 */
public record Mismatch(String checkId, Long accountId, Subject subject, String field, BigDecimal expected, BigDecimal actual) {
}
