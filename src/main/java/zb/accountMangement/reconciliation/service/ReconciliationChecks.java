package zb.accountMangement.reconciliation.service;

import java.util.List;
import zb.accountMangement.reconciliation.model.ReconciliationCheck;

/**
 * 검사 SQL 목록. 앱의 계산을 같이 믿지 않도록 수수료율까지 SQL에 따로 적음.
 * 다른 DB에서도 돌도록 표준 SQL만 쓰고, 값이 크게 깨진 줄 하나 때문에 검사 전체가 범위 초과로 멈추지 않도록 곱과 합은 DECIMAL로 계산함
 */
final class ReconciliationChecks {

	static final List<ReconciliationCheck> ALL = List.of(
			// 잔액 = 거래 기록 금액 합계
			new ReconciliationCheck("R-1", """
					SELECT a.id AS account_id, COALESCE(t.total, 0) AS expected, a.balance AS actual
					FROM account a
					LEFT JOIN (SELECT account_id, SUM(amount) AS total FROM transaction GROUP BY account_id) t ON t.account_id = a.id
					WHERE a.balance <> COALESCE(t.total, 0)
					"""),
			// 잔액 = 가장 최근 거래 기록의 거래 후 잔액
			new ReconciliationCheck("R-2", """
					SELECT a.id AS account_id, COALESCE(t.balance_after, 0) AS expected, a.balance AS actual
					FROM account a
					LEFT JOIN (SELECT account_id, balance_after,
					                  ROW_NUMBER() OVER (PARTITION BY account_id ORDER BY id DESC) AS recency
					           FROM transaction) t ON t.account_id = a.id AND t.recency = 1
					WHERE a.balance <> COALESCE(t.balance_after, 0)
					"""),
			// 0 <= 묶인 금액 <= 잔액
			new ReconciliationCheck("R-3", """
					SELECT id AS account_id, CASE WHEN held_amount < 0 THEN 0 ELSE balance END AS expected, held_amount AS actual
					FROM account
					WHERE held_amount < 0 OR held_amount > balance
					"""),
			// 묶인 금액 = 미체결 매수 주문의 주문 대금 + 매매 수수료(0.015%, 원 미만 버림)
			new ReconciliationCheck("R-4", """
					SELECT a.id AS account_id, COALESCE(o.hold, 0) AS expected, a.held_amount AS actual
					FROM account a
					LEFT JOIN (SELECT account_id, SUM(amount + FLOOR(amount * 0.00015)) AS hold
					           FROM (SELECT account_id, CAST(price AS DECIMAL(38, 0)) * quantity AS amount
					                 FROM trading WHERE status = 'PENDING' AND type = 'BUY') p
					           GROUP BY account_id) o ON o.account_id = a.id
					WHERE a.held_amount <> COALESCE(o.hold, 0)
					"""),
			// (계좌, 종목)의 묶인 수량 = 미체결 매도 주문 수량
			new ReconciliationCheck("R-5", """
					SELECT q.account_id, SUM(q.should_be) AS expected, SUM(q.recorded) AS actual
					FROM (SELECT account_id, stock_id, 0 AS should_be, held_quantity AS recorded FROM stock_balance
					      UNION ALL
					      SELECT account_id, stock_id, quantity, 0 FROM trading WHERE status = 'PENDING' AND type = 'SELL') q
					GROUP BY q.account_id, q.stock_id
					HAVING SUM(q.should_be) <> SUM(q.recorded)
					"""),
			// (계좌, 종목)의 보유 수량 = 체결 매수 - 체결 매도 + 이체(보낸 쪽이 음수)
			new ReconciliationCheck("R-6", """
					SELECT q.account_id, SUM(q.should_be) AS expected, SUM(q.recorded) AS actual
					FROM (SELECT account_id, stock_id, 0 AS should_be, quantity AS recorded FROM stock_balance
					      UNION ALL
					      SELECT account_id, stock_id, CASE WHEN type = 'SELL' THEN -quantity ELSE quantity END, 0
					      FROM trading WHERE status = 'FILLED' OR type = 'TRANSFER') q
					GROUP BY q.account_id, q.stock_id
					HAVING SUM(q.should_be) <> SUM(q.recorded)
					"""),
			// 해지된 계좌에는 잔액, 묶인 금액, 보유 주식, 미체결 주문이 없음
			new ReconciliationCheck("R-7", """
					SELECT id AS account_id, 0 AS expected, balance AS actual
					FROM account WHERE status = 'DELETED' AND balance <> 0
					UNION ALL
					SELECT id, 0, held_amount FROM account WHERE status = 'DELETED' AND held_amount <> 0
					UNION ALL
					SELECT a.id, 0, b.quantity FROM account a JOIN stock_balance b ON b.account_id = a.id WHERE a.status = 'DELETED'
					UNION ALL
					SELECT a.id, 0, o.quantity FROM account a JOIN trading o ON o.account_id = a.id
					WHERE a.status = 'DELETED' AND o.status = 'PENDING'
					"""),
			// 탈퇴한 회원에게 해지되지 않은 계좌가 없음
			new ReconciliationCheck("R-8", """
					SELECT a.id AS account_id, 0 AS expected, 1 AS actual
					FROM account a JOIN member m ON m.id = a.member_id
					WHERE (m.deleted_at IS NOT NULL OR m.role = 'WITHDRAWN') AND COALESCE(a.status, 'NONE') <> 'DELETED'
					"""),
			// 거래 후 잔액 = 앞 줄의 거래 후 잔액 + 이 줄의 금액
			new ReconciliationCheck("R-9", """
					SELECT account_id, previous + amount AS expected, balance_after AS actual
					FROM (SELECT account_id, amount, balance_after,
					             CAST(LAG(balance_after, 1, 0) OVER (PARTITION BY account_id ORDER BY id) AS DECIMAL(38, 0)) AS previous
					      FROM transaction) t
					WHERE balance_after <> previous + amount
					"""),
			// 다른 테이블을 가리키는 값이 실제로 있는 행을 가리킴
			new ReconciliationCheck("R-10", """
					SELECT r.id AS account_id, 1 AS expected, 0 AS actual
					FROM account r WHERE NOT EXISTS (SELECT 1 FROM member x WHERE x.id = r.member_id)
					UNION ALL
					SELECT r.account_id, 1, 0 FROM transaction r
					WHERE NOT EXISTS (SELECT 1 FROM account x WHERE x.id = r.account_id)
					UNION ALL
					SELECT r.account_id, 1, 0 FROM transaction r
					WHERE r.counterparty_account_id IS NOT NULL
					  AND NOT EXISTS (SELECT 1 FROM account x WHERE x.id = r.counterparty_account_id)
					UNION ALL
					SELECT r.account_id, 1, 0 FROM transaction r
					WHERE r.order_id IS NOT NULL AND NOT EXISTS (SELECT 1 FROM trading x WHERE x.id = r.order_id)
					UNION ALL
					SELECT r.account_id, 1, 0 FROM transaction r
					WHERE r.stock_transfer_id IS NOT NULL AND NOT EXISTS (SELECT 1 FROM trading x WHERE x.id = r.stock_transfer_id)
					UNION ALL
					SELECT r.account_id, 1, 0 FROM stock_balance r
					WHERE NOT EXISTS (SELECT 1 FROM account x WHERE x.id = r.account_id)
					UNION ALL
					SELECT r.account_id, 1, 0 FROM stock_balance r
					WHERE NOT EXISTS (SELECT 1 FROM stock x WHERE x.id = r.stock_id)
					UNION ALL
					SELECT r.account_id, 1, 0 FROM trading r
					WHERE NOT EXISTS (SELECT 1 FROM account x WHERE x.id = r.account_id)
					UNION ALL
					SELECT r.account_id, 1, 0 FROM trading r
					WHERE NOT EXISTS (SELECT 1 FROM stock x WHERE x.id = r.stock_id)
					UNION ALL
					SELECT r.account_id, 1, 0 FROM trading r
					WHERE r.stock_transfer_id IS NOT NULL AND NOT EXISTS (SELECT 1 FROM trading x WHERE x.id = r.stock_transfer_id)
					UNION ALL
					SELECT t.account_id, 1, 0 FROM system_entry r LEFT JOIN transaction t ON t.id = r.transaction_id
					WHERE t.id IS NULL OR NOT EXISTS (SELECT 1 FROM system_account x WHERE x.code = r.system_account)
					"""),
			// 체결된 주문만 체결가와 체결 시각이 있고, 체결가가 주문가보다 불리하지 않으며, 이체는 항상 체결이고, 수량과 가격이 양수
			new ReconciliationCheck("R-11", """
					SELECT account_id, expected, actual
					FROM (SELECT account_id, CASE WHEN status = 'FILLED' THEN 2 ELSE 0 END AS expected,
					             CASE WHEN filled_price IS NULL THEN 0 ELSE 1 END + CASE WHEN trade_at IS NULL THEN 0 ELSE 1 END AS actual
					      FROM trading) f
					WHERE actual <> expected
					UNION ALL
					SELECT account_id, price, filled_price FROM trading
					WHERE (type = 'BUY' AND filled_price > price) OR (type = 'SELL' AND filled_price < price)
					UNION ALL
					SELECT account_id, 1, 0 FROM trading WHERE type = 'TRANSFER' AND status <> 'FILLED'
					UNION ALL
					SELECT account_id, 1, LEAST(quantity, price, COALESCE(filled_price, price)) FROM trading
					WHERE type IN ('BUY', 'SELL') AND LEAST(quantity, price, COALESCE(filled_price, price)) <= 0
					"""),
			// 보유 수량 > 0, 0 <= 묶인 수량 <= 보유 수량, 평균단가 >= 0
			new ReconciliationCheck("R-12", """
					SELECT account_id, 1 AS expected, quantity AS actual FROM stock_balance WHERE quantity <= 0
					UNION ALL
					SELECT account_id, 0, held_quantity FROM stock_balance WHERE held_quantity < 0
					UNION ALL
					SELECT account_id, quantity, held_quantity FROM stock_balance WHERE held_quantity > quantity
					UNION ALL
					SELECT account_id, 0, avg_price FROM stock_balance WHERE avg_price < 0
					""")
	);

	private ReconciliationChecks() {
	}
}
