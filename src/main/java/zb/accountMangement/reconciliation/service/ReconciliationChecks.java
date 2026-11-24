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
					SELECT a.id AS account_id, 'NONE' AS subject_kind, NULL AS subject_id, 'balance' AS field,
					       COALESCE(t.total, 0) AS expected, a.balance AS actual
					FROM account a
					LEFT JOIN (SELECT account_id, SUM(amount) AS total FROM transaction GROUP BY account_id) t ON t.account_id = a.id
					WHERE a.balance <> COALESCE(t.total, 0)
					"""),
			// 잔액 = 가장 최근 거래 기록의 거래 후 잔액
			new ReconciliationCheck("R-2", """
					SELECT a.id AS account_id, CASE WHEN t.id IS NULL THEN 'NONE' ELSE 'TRANSACTION' END AS subject_kind, t.id AS subject_id, 'balance' AS field,
					       COALESCE(t.balance_after, 0) AS expected, a.balance AS actual
					FROM account a
					LEFT JOIN (SELECT id, account_id, balance_after,
					                  ROW_NUMBER() OVER (PARTITION BY account_id ORDER BY id DESC) AS recency
					           FROM transaction) t ON t.account_id = a.id AND t.recency = 1
					WHERE a.balance <> COALESCE(t.balance_after, 0)
					"""),
			// 0 <= 묶인 금액 <= 잔액
			new ReconciliationCheck("R-3", """
					SELECT id AS account_id, 'NONE' AS subject_kind, NULL AS subject_id, 'held_amount' AS field,
					       CASE WHEN held_amount < 0 THEN 0 ELSE balance END AS expected, held_amount AS actual
					FROM account
					WHERE held_amount < 0 OR held_amount > balance
					"""),
			// 묶인 금액 = 미체결 매수 주문의 주문 대금 + 매매 수수료(0.015%, 원 미만 버림)
			new ReconciliationCheck("R-4", """
					SELECT a.id AS account_id, 'NONE' AS subject_kind, NULL AS subject_id, 'held_amount' AS field,
					       COALESCE(o.hold, 0) AS expected, a.held_amount AS actual
					FROM account a
					LEFT JOIN (SELECT account_id, SUM(amount + FLOOR(amount * 0.00015)) AS hold
					           FROM (SELECT account_id, CAST(price AS DECIMAL(38, 0)) * quantity AS amount
					                 FROM trading WHERE status = 'PENDING' AND type = 'BUY') p
					           GROUP BY account_id) o ON o.account_id = a.id
					WHERE a.held_amount <> COALESCE(o.hold, 0)
					"""),
			// (계좌, 종목)의 묶인 수량 = 미체결 매도 주문 수량
			new ReconciliationCheck("R-5", """
					SELECT q.account_id, 'STOCK' AS subject_kind, q.stock_id AS subject_id, 'held_quantity' AS field,
					       SUM(q.should_be) AS expected, SUM(q.recorded) AS actual
					FROM (SELECT account_id, stock_id, 0 AS should_be, held_quantity AS recorded FROM stock_balance
					      UNION ALL
					      SELECT account_id, stock_id, quantity, 0 FROM trading WHERE status = 'PENDING' AND type = 'SELL') q
					GROUP BY q.account_id, q.stock_id
					HAVING SUM(q.should_be) <> SUM(q.recorded)
					"""),
			// (계좌, 종목)의 보유 수량 = 체결 매수 - 체결 매도 + 이체(보낸 쪽이 음수)
			new ReconciliationCheck("R-6", """
					SELECT q.account_id, 'STOCK' AS subject_kind, q.stock_id AS subject_id, 'quantity' AS field,
					       SUM(q.should_be) AS expected, SUM(q.recorded) AS actual
					FROM (SELECT account_id, stock_id, 0 AS should_be, quantity AS recorded FROM stock_balance
					      UNION ALL
					      SELECT account_id, stock_id, CASE WHEN type = 'SELL' THEN -quantity ELSE quantity END, 0
					      FROM trading WHERE status = 'FILLED' OR type = 'TRANSFER') q
					GROUP BY q.account_id, q.stock_id
					HAVING SUM(q.should_be) <> SUM(q.recorded)
					"""),
			// 해지된 계좌에는 잔액, 묶인 금액, 보유 주식, 미체결 주문이 없음
			new ReconciliationCheck("R-7", """
					SELECT id AS account_id, 'NONE' AS subject_kind, NULL AS subject_id, 'balance' AS field, 0 AS expected, balance AS actual
					FROM account WHERE status = 'DELETED' AND balance <> 0
					UNION ALL
					SELECT id, 'NONE', NULL, 'held_amount', 0, held_amount FROM account WHERE status = 'DELETED' AND held_amount <> 0
					UNION ALL
					SELECT a.id, 'STOCK', b.stock_id, 'quantity', 0, b.quantity
					FROM account a JOIN stock_balance b ON b.account_id = a.id WHERE a.status = 'DELETED'
					UNION ALL
					SELECT a.id, 'ORDER', o.id, 'quantity', 0, o.quantity FROM account a JOIN trading o ON o.account_id = a.id
					WHERE a.status = 'DELETED' AND o.status = 'PENDING'
					"""),
			// 탈퇴한 회원에게 해지되지 않은 계좌가 없음
			new ReconciliationCheck("R-8", """
					SELECT a.id AS account_id, 'MEMBER' AS subject_kind, m.id AS subject_id, 'open_account_rows' AS field, 0 AS expected, 1 AS actual
					FROM account a JOIN member m ON m.id = a.member_id
					WHERE (m.deleted_at IS NOT NULL OR m.role = 'WITHDRAWN') AND COALESCE(a.status, 'NONE') <> 'DELETED'
					"""),
			// 거래 후 잔액 = 앞 줄의 거래 후 잔액 + 이 줄의 금액
			new ReconciliationCheck("R-9", """
					SELECT account_id, 'TRANSACTION' AS subject_kind, id AS subject_id, 'balance_after' AS field,
					       previous + amount AS expected, balance_after AS actual
					FROM (SELECT id, account_id, amount, balance_after,
					             CAST(LAG(balance_after, 1, 0) OVER (PARTITION BY account_id ORDER BY id) AS DECIMAL(38, 0)) AS previous
					      FROM transaction) t
					WHERE balance_after <> previous + amount
					"""),
			// 다른 테이블을 가리키는 값이 실제로 있는 행을 가리킴
			new ReconciliationCheck("R-10", """
					SELECT r.id AS account_id, 'NONE' AS subject_kind, NULL AS subject_id, 'member_rows' AS field, 1 AS expected, 0 AS actual
					FROM account r WHERE NOT EXISTS (SELECT 1 FROM member x WHERE x.id = r.member_id)
					UNION ALL
					SELECT r.account_id, 'TRANSACTION', r.id, 'account_rows', 1, 0 FROM transaction r
					WHERE NOT EXISTS (SELECT 1 FROM account x WHERE x.id = r.account_id)
					UNION ALL
					SELECT r.account_id, 'TRANSACTION', r.id, 'counterparty_account_rows', 1, 0 FROM transaction r
					WHERE r.counterparty_account_id IS NOT NULL AND NOT EXISTS (SELECT 1 FROM account x WHERE x.id = r.counterparty_account_id)
					UNION ALL
					SELECT r.account_id, 'TRANSACTION', r.id, 'order_rows', 1, 0 FROM transaction r
					WHERE r.order_id IS NOT NULL AND NOT EXISTS (SELECT 1 FROM trading x WHERE x.id = r.order_id)
					UNION ALL
					SELECT r.account_id, 'TRANSACTION', r.id, 'stock_transfer_rows', 1, 0 FROM transaction r
					WHERE r.stock_transfer_id IS NOT NULL AND NOT EXISTS (SELECT 1 FROM trading x WHERE x.id = r.stock_transfer_id)
					UNION ALL
					SELECT r.account_id, 'STOCK', r.stock_id, 'account_rows', 1, 0 FROM stock_balance r
					WHERE NOT EXISTS (SELECT 1 FROM account x WHERE x.id = r.account_id)
					UNION ALL
					SELECT r.account_id, 'STOCK', r.stock_id, 'stock_rows', 1, 0 FROM stock_balance r
					WHERE NOT EXISTS (SELECT 1 FROM stock x WHERE x.id = r.stock_id)
					UNION ALL
					SELECT r.account_id, CASE WHEN r.type = 'TRANSFER' THEN 'STOCK_TRANSFER' ELSE 'ORDER' END, r.id, 'account_rows', 1, 0 FROM trading r
					WHERE NOT EXISTS (SELECT 1 FROM account x WHERE x.id = r.account_id)
					UNION ALL
					SELECT r.account_id, CASE WHEN r.type = 'TRANSFER' THEN 'STOCK_TRANSFER' ELSE 'ORDER' END, r.id, 'stock_rows', 1, 0 FROM trading r
					WHERE NOT EXISTS (SELECT 1 FROM stock x WHERE x.id = r.stock_id)
					UNION ALL
					SELECT r.account_id, CASE WHEN r.type = 'TRANSFER' THEN 'STOCK_TRANSFER' ELSE 'ORDER' END, r.id, 'stock_transfer_rows', 1, 0 FROM trading r
					WHERE r.stock_transfer_id IS NOT NULL AND NOT EXISTS (SELECT 1 FROM trading x WHERE x.id = r.stock_transfer_id)
					UNION ALL
					SELECT NULL, 'SYSTEM_ENTRY', r.id, 'transaction_rows', 1, 0 FROM system_entry r
					WHERE NOT EXISTS (SELECT 1 FROM transaction x WHERE x.id = r.transaction_id)
					UNION ALL
					SELECT t.account_id, 'SYSTEM_ENTRY', r.id, 'system_account_rows', 1, 0 FROM system_entry r LEFT JOIN transaction t ON t.id = r.transaction_id
					WHERE NOT EXISTS (SELECT 1 FROM system_account x WHERE x.code = r.system_account)
					"""),
			// 체결된 주문만 체결가와 체결 시각이 있고, 체결가가 주문가보다 불리하지 않으며, 이체는 항상 체결이고, 수량과 가격이 양수
			new ReconciliationCheck("R-11", """
					SELECT account_id, CASE WHEN type = 'TRANSFER' THEN 'STOCK_TRANSFER' ELSE 'ORDER' END AS subject_kind, id AS subject_id, 'filled_values' AS field, expected, actual
					FROM (SELECT id, account_id, type, CASE WHEN status = 'FILLED' THEN 2 ELSE 0 END AS expected,
					             CASE WHEN filled_price IS NULL THEN 0 ELSE 1 END + CASE WHEN trade_at IS NULL THEN 0 ELSE 1 END AS actual
					      FROM trading) f
					WHERE actual <> expected
					UNION ALL
					SELECT account_id, 'ORDER', id, 'filled_price', price, filled_price FROM trading
					WHERE (type = 'BUY' AND filled_price > price) OR (type = 'SELL' AND filled_price < price)
					UNION ALL
					SELECT account_id, 'STOCK_TRANSFER', id, 'filled_rows', 1, 0 FROM trading WHERE type = 'TRANSFER' AND status <> 'FILLED'
					UNION ALL
					SELECT account_id, 'ORDER', id, 'quantity', 1, quantity FROM trading WHERE type IN ('BUY', 'SELL') AND quantity <= 0
					UNION ALL
					SELECT account_id, 'ORDER', id, 'price', 1, price FROM trading WHERE type IN ('BUY', 'SELL') AND price <= 0
					UNION ALL
					SELECT account_id, 'ORDER', id, 'filled_price', 1, filled_price FROM trading WHERE type IN ('BUY', 'SELL') AND filled_price <= 0
					"""),
			// 보유 수량 > 0, 0 <= 묶인 수량 <= 보유 수량, 평균단가 >= 0
			new ReconciliationCheck("R-12", """
					SELECT account_id, 'STOCK' AS subject_kind, stock_id AS subject_id, 'quantity' AS field, 1 AS expected, quantity AS actual
					FROM stock_balance WHERE quantity <= 0
					UNION ALL
					SELECT account_id, 'STOCK', stock_id, 'held_quantity', 0, held_quantity FROM stock_balance WHERE held_quantity < 0
					UNION ALL
					SELECT account_id, 'STOCK', stock_id, 'held_quantity', quantity, held_quantity FROM stock_balance WHERE held_quantity > quantity
					UNION ALL
					SELECT account_id, 'STOCK', stock_id, 'avg_price', 0, avg_price FROM stock_balance WHERE avg_price < 0
					"""),
			// 체결된 주문마다 같은 계좌에 대금 한 줄과, 0원이 아니면 수수료 한 줄. 그 밖의 매매 기록은 없음
			new ReconciliationCheck("R-13", """
					SELECT account_id, 'ORDER' AS subject_kind, order_id AS subject_id,
					       CASE WHEN should_be <> recorded THEN CONCAT(type, '_amount') ELSE CONCAT(type, '_rows') END AS field,
					       CASE WHEN should_be <> recorded THEN should_be ELSE should_rows END AS expected,
					       CASE WHEN should_be <> recorded THEN recorded ELSE recorded_rows END AS actual
					FROM (SELECT account_id, order_id, type, SUM(should_be) AS should_be, SUM(recorded) AS recorded,
					             SUM(should_rows) AS should_rows, SUM(recorded_rows) AS recorded_rows
					      FROM (SELECT account_id, id AS order_id, CASE WHEN type = 'BUY' THEN 'STOCK_BUY' ELSE 'STOCK_SELL' END AS type,
					                   CASE WHEN type = 'BUY' THEN -1 ELSE 1 END * CAST(filled_price AS DECIMAL(38, 0)) * quantity AS should_be,
					                   0 AS recorded, 1 AS should_rows, 0 AS recorded_rows
					            FROM trading WHERE status = 'FILLED' AND type IN ('BUY', 'SELL')
					            UNION ALL
					            SELECT account_id, order_id, 'FEE', -fee, 0, 1, 0
					            FROM (SELECT account_id, id AS order_id, FLOOR(CAST(filled_price AS DECIMAL(38, 0)) * quantity * 0.00015) AS fee
					                  FROM trading WHERE status = 'FILLED' AND type IN ('BUY', 'SELL')) f
					            WHERE fee > 0
					            UNION ALL
					            SELECT account_id, order_id, type, 0, amount, 0, 1
					            FROM transaction
					            WHERE type IN ('STOCK_BUY', 'STOCK_SELL') OR (type = 'FEE' AND stock_transfer_id IS NULL)) q
					      GROUP BY account_id, order_id, type) g
					WHERE should_be <> recorded OR should_rows <> recorded_rows
					"""),
			// 주식 이체는 보낸 줄과 받은 줄이 한 쌍이고, 다른 회원이면 보낸 계좌에 시세 기준 1%(원 미만 버림)의 수수료 한 줄. 0원이면 줄이 없음.
			// 시세를 남기기 전의 이체(시세 0)는 금액을 다시 계산할 수 없어, 있는 수수료가 보낸 계좌의 음수 한 줄인지만 봄
			new ReconciliationCheck("R-14", """
					WITH pair AS (
					  SELECT t.id, t.account_id, t.stock_id, t.price, t.filled_price, t.market_price, t.quantity,
					         CASE WHEN t.id = t.stock_transfer_id THEN -1 ELSE 1 END AS direction, m.id AS mate_id, m.account_id AS mate_account_id,
					         m.stock_id AS mate_stock_id, m.price AS mate_price, m.market_price AS mate_market_price, m.quantity AS mate_quantity
					  FROM trading t
					  LEFT JOIN trading m ON m.stock_transfer_id = t.stock_transfer_id AND m.id <> t.id
					  WHERE t.type = 'TRANSFER')
					SELECT account_id, 'STOCK_TRANSFER' AS subject_kind, id AS subject_id, 'pair_rows' AS field, 1 AS expected, 0 AS actual
					FROM pair WHERE mate_id IS NULL
					UNION ALL
					SELECT account_id, 'STOCK_TRANSFER', id, 'quantity', -mate_quantity, quantity FROM pair WHERE quantity <> -mate_quantity
					UNION ALL
					SELECT account_id, 'STOCK_TRANSFER', id, 'quantity_sign', direction, SIGN(quantity)
					FROM pair WHERE mate_id IS NOT NULL AND SIGN(quantity) <> direction
					UNION ALL
					SELECT account_id, 'STOCK_TRANSFER', id, 'account_rows', 2, 1 FROM pair WHERE account_id = mate_account_id
					UNION ALL
					SELECT account_id, 'STOCK_TRANSFER', id, 'stock_id', mate_stock_id, stock_id FROM pair WHERE stock_id <> mate_stock_id
					UNION ALL
					SELECT account_id, 'STOCK_TRANSFER', id, 'price', mate_price, price FROM pair WHERE price <> mate_price
					UNION ALL
					SELECT account_id, 'STOCK_TRANSFER', id, 'filled_price', price, filled_price FROM pair WHERE filled_price <> price
					UNION ALL
					SELECT account_id, 'STOCK_TRANSFER', id, 'market_price', mate_market_price, market_price
					FROM pair WHERE market_price <> mate_market_price
					UNION ALL
					SELECT account_id, 'STOCK_TRANSFER', id, 'market_price_rows', 1, 0 FROM pair WHERE market_price IS NULL
					UNION ALL
					SELECT account_id, 'STOCK_TRANSFER', stock_transfer_id,
					       CASE WHEN should_be <> recorded THEN 'FEE_amount' ELSE 'FEE_rows' END,
					       CASE WHEN should_be <> recorded THEN should_be ELSE should_rows END,
					       CASE WHEN should_be <> recorded THEN recorded ELSE recorded_rows END
					FROM (SELECT account_id, stock_transfer_id, SUM(should_be) AS should_be, SUM(recorded) AS recorded,
					             SUM(should_rows) AS should_rows, SUM(recorded_rows) AS recorded_rows
					      FROM (SELECT account_id, stock_transfer_id, -fee AS should_be, 0 AS recorded, 1 AS should_rows, 0 AS recorded_rows
					            FROM (SELECT s.account_id, s.id AS stock_transfer_id,
					                         CASE WHEN s.market_price = 0 THEN (SELECT -MIN(x.amount) FROM transaction x WHERE x.stock_transfer_id = s.id)
					                              ELSE FLOOR(CAST(s.market_price AS DECIMAL(38, 0)) * -s.quantity * 0.01) END AS fee
					                  FROM trading s
					                  JOIN trading r ON r.stock_transfer_id = s.id AND r.id <> s.id
					                  JOIN account sa ON sa.id = s.account_id
					                  JOIN account ra ON ra.id = r.account_id
					                  WHERE sa.member_id <> ra.member_id) f
					            WHERE fee > 0
					            UNION ALL
					            SELECT account_id, stock_transfer_id, 0, amount, 0, 1 FROM transaction WHERE stock_transfer_id IS NOT NULL) q
					      GROUP BY account_id, stock_transfer_id) g
					WHERE should_be <> recorded OR should_rows <> recorded_rows
					"""),
			// 송금은 보낸 줄(음수)과 받은 줄(양수)이 한 쌍이고 금액 합이 0이며 서로의 계좌를 상대로 가짐
			new ReconciliationCheck("R-16", """
					WITH pair AS (
					  SELECT t.id, t.account_id, t.type, t.amount, t.counterparty_account_id, CASE WHEN t.type = 'TRANSFER_OUT' THEN -1 ELSE 1 END AS direction,
					         m.id AS mate_id, m.account_id AS mate_account_id, m.type AS mate_type, m.amount AS mate_amount
					  FROM transaction t
					  LEFT JOIN transaction m ON m.cash_transfer_id = t.cash_transfer_id AND m.id <> t.id
					  WHERE t.type IN ('TRANSFER_OUT', 'TRANSFER_IN'))
					SELECT account_id, 'TRANSACTION' AS subject_kind, id AS subject_id, 'pair_rows' AS field, 1 AS expected, 0 AS actual
					FROM pair WHERE mate_id IS NULL
					UNION ALL
					SELECT account_id, 'TRANSACTION', id, CONCAT(type, '_rows'), 1, 2 FROM pair WHERE type = mate_type
					UNION ALL
					SELECT account_id, 'TRANSACTION', id, 'amount', -mate_amount, amount FROM pair WHERE amount <> -mate_amount
					UNION ALL
					SELECT account_id, 'TRANSACTION', id, 'amount_sign', direction, SIGN(amount)
					FROM pair WHERE mate_id IS NOT NULL AND SIGN(amount) <> direction
					UNION ALL
					SELECT account_id, 'TRANSACTION', id, 'counterparty_account_id', mate_account_id, counterparty_account_id
					FROM pair WHERE mate_account_id <> COALESCE(counterparty_account_id, 0)
					"""),
			// 송금이 아닌 거래마다 반대 금액의 시스템 기록이 한 줄이고 계정이 종류와 맞음. 입금은 양수, 출금은 음수여야 반대 금액도 맞음
			new ReconciliationCheck("R-17", """
					SELECT account_id, 'TRANSACTION' AS subject_kind, id AS subject_id, field,
					       CASE field WHEN 'system_entry_amount' THEN should_be WHEN 'system_entry_rows' THEN should_rows ELSE 1 END AS expected,
					       CASE field WHEN 'system_entry_amount' THEN recorded WHEN 'system_entry_rows' THEN recorded_rows ELSE 0 END AS actual
					FROM (SELECT t.*, COALESCE(e.total, 0) AS recorded, COALESCE(e.line_count, 0) AS recorded_rows,
					             CASE WHEN COALESCE(e.total, 0) <> t.should_be THEN 'system_entry_amount'
					                  WHEN COALESCE(e.line_count, 0) <> t.should_rows THEN 'system_entry_rows'
					                  WHEN e.code <> t.code THEN 'system_account_rows' END AS field
					      FROM (SELECT id, account_id,
					                   CASE WHEN type IN ('TRANSFER_OUT', 'TRANSFER_IN') THEN 0 WHEN type = 'DEPOSIT' THEN -ABS(amount)
					                        WHEN type = 'WITHDRAW' THEN ABS(amount) ELSE -amount END AS should_be,
					                   CASE WHEN type IN ('TRANSFER_OUT', 'TRANSFER_IN') THEN 0 ELSE 1 END AS should_rows,
					                   CASE WHEN type IN ('DEPOSIT', 'WITHDRAW') THEN 'EXTERNAL_CASH'
					                        WHEN type IN ('STOCK_BUY', 'STOCK_SELL') THEN 'TRADE_COUNTERPARTY' ELSE 'FEE_INCOME' END AS code
					            FROM transaction) t
					      LEFT JOIN (SELECT transaction_id, COUNT(*) AS line_count, SUM(amount) AS total, MIN(system_account) AS code
					                 FROM system_entry GROUP BY transaction_id) e ON e.transaction_id = t.id) c
					WHERE field IS NOT NULL
					UNION ALL
					SELECT NULL, 'SYSTEM_ENTRY', e.id, 'system_entry_amount', 0, e.amount FROM system_entry e
					WHERE NOT EXISTS (SELECT 1 FROM transaction t WHERE t.id = e.transaction_id)
					"""),
			// 회원 거래 기록과 시스템 기록을 모두 더하면 0
			new ReconciliationCheck("R-18", """
					SELECT NULL AS account_id, 'NONE' AS subject_kind, NULL AS subject_id, 'total_amount' AS field, 0 AS expected, total AS actual
					FROM (SELECT SUM(amount) AS total
					      FROM (SELECT amount FROM transaction UNION ALL SELECT amount FROM system_entry) a) s
					WHERE total <> 0
					""")
	);

	private ReconciliationChecks() {
	}
}
