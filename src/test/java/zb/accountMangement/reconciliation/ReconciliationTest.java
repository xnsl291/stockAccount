package zb.accountMangement.reconciliation;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.LongStream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import zb.accountMangement.account.model.entity.Account;
import zb.accountMangement.member.model.entity.Member;
import zb.accountMangement.reconciliation.model.CheckResult;
import zb.accountMangement.reconciliation.model.Mismatch;
import zb.accountMangement.reconciliation.model.Subject;
import zb.accountMangement.reconciliation.service.ReconciliationService;
import zb.accountMangement.stock.model.entity.Stock;
import zb.accountMangement.support.ApiTest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 장부 값을 하나씩 틀어 놓으면 그 계좌와 그 검사만 나오는지.
 * 실제 스키마에는 커밋하지 않고 받아 주는지만 보고, 검사는 제약이 없는 사본에서 돌려 DB가 거절하는 값까지 잡는지 확인함
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ReconciliationTest extends ApiTest {

	private static final List<String> TABLES = List.of("member", "account", "stock", "stock_balance", "trading", "transaction", "system_entry");
	private static final String ENTRY_COLUMNS = "id, transaction_id, transaction_type, transaction_amount, system_account, created_at";

	@Autowired
	JdbcTemplate jdbcTemplate;
	@Autowired
	TransactionTemplate transactionTemplate;
	@Autowired
	ReconciliationService reconciliationService;
	@Value("${spring.datasource.url}")
	String url;
	@Value("${spring.datasource.username}")
	String username;
	@Value("${spring.datasource.password}")
	String password;

	private final Map<String, Long> accounts = new HashMap<>();
	private final Map<String, Long> others = new HashMap<>();
	private final Map<String, Long> firstIds = new HashMap<>();
	private SingleConnectionDataSource copyDataSource;
	private JdbcTemplate copy;

	@BeforeAll
	void 거래를_섞어_놓고_제약_없는_사본을_만든다() throws Exception {
		for (String table : TABLES)
			firstIds.put(table, jdbcTemplate.queryForObject("select coalesce(max(id), 0) + 1 from " + table, Long.class));
		makeLedger();

		jdbcTemplate.execute("create database ledger_copy");
		for (String table : TABLES)
			jdbcTemplate.execute("create table ledger_copy." + table
					+ (table.equals("system_entry") ? " (amount bigint generated always as (-transaction_amount) stored)" : "")
					+ " as select " + columnsOf(table) + " from " + table + " limit 0");
		jdbcTemplate.execute("create table ledger_copy.system_account as select * from system_account");
		copyDataSource = new SingleConnectionDataSource(url.replaceFirst("/test(?=\\?|$)", "/ledger_copy"), username, password, true);
		copy = new JdbcTemplate(copyDataSource);
	}

	@AfterAll
	void 사본을_지운다() {
		copyDataSource.destroy();
		jdbcTemplate.execute("drop database ledger_copy");
	}

	@BeforeEach
	void 사본을_처음_상태로_되돌린다() {
		for (String table : TABLES) {
			copy.update("delete from " + table);
			copy.update("insert into " + table + (table.equals("system_entry") ? " (" + ENTRY_COLUMNS + ")" : "")
					+ " select " + columnsOf(table) + " from test." + table + " where id >= ?", firstIds.get(table));
		}
	}

	@Test
	void 정상_거래만_있으면_불일치가_없다() {
		assertThat(mismatchesInCopy()).isEmpty();
		List<CheckResult> results = reconciliationService.findMismatches();
		assertThat(results)
				.as("다른 테스트가 남긴 불일치로 결과가 잘리면 이 계좌가 빠져도 통과하므로 잘리지 않아야 함")
				.allMatch(result -> result.total() == result.mismatches().size());
		assertThat(results).flatExtracting(CheckResult::mismatches).extracting(Mismatch::accountId)
				.doesNotContainAnyElementsOf(accounts.values());
	}

	@Test
	void 시세를_남기기_전의_이체는_수수료_금액을_보지_않는다() {
		copy.update("update trading set market_price = 0 where stock_transfer_id = ?", others.get("paidTransfer"));

		assertThat(mismatchesInCopy()).isEmpty();
	}

	@Test
	void 검사마다_100건까지만_돌려주고_전체_수를_함께_알려_준다() {
		for (int i = 0; i < 150; i++)
			copy.update("insert into transaction (id, account_id, type, amount, balance_after) values (?, ?, 'DEPOSIT', 1, ?)",
					100_000_150 - i, accounts.get("cash"), 650 - i);
		copy.update("update account set balance = 650 where id = ?", accounts.get("cash"));

		Map<String, CheckResult> results = new ReconciliationService(copy).findMismatches().stream()
				.collect(Collectors.toMap(CheckResult::checkId, Function.identity()));

		assertThat(results).hasSize(17);
		assertThat(results.get("R-17").total()).isEqualTo(150);
		assertThat(results.get("R-17").mismatches()).extracting(mismatch -> mismatch.subject().id())
				.containsExactlyElementsOf(LongStream.rangeClosed(100_000_001, 100_000_100).boxed().toList());
		assertThat(results.get("R-18").total()).isEqualTo(1);
		assertThat(results.get("R-1").total()).isZero();
	}

	// 칸 순서: 값을 트는 SQL | 실제 DB에서 거절하는 제약(받아 주면 -) | 보고해야 하는 불일치 전부(검사, 계좌, 기록 종류와 id, 견준 값, 기대값, 실제값)
	@ParameterizedTest
	@CsvSource(delimiter = '|', quoteCharacter = '~', value = {
			// 잔액 칸을 고치면 합계(R-1)와 최근 거래 후 잔액(R-2) 둘 다와 어긋남
			"update account set balance = balance + 1 where id = {cash} | - | R-1 cash NONE - balance 500 501, R-2 cash TRANSACTION {cashDeposit} balance 500 501",
			"update transaction set balance_after = balance_after + 1 where account_id = {cash} | - | R-2 cash TRANSACTION {cashDeposit} balance 501 500, R-9 cash TRANSACTION {cashDeposit} balance_after 500 501",
			"delete from system_entry where transaction_id = {withdraw}; delete from transaction where id = {withdraw} | - | R-1 main NONE - balance 964771 954771, R-9 main TRANSACTION {buyAmount} balance_after 950000 940000",
			"update account set held_amount = balance + 1 where id = {cash} | 'chk_account_held_within_balance' | R-3 cash NONE - held_amount 500 501, R-4 cash NONE - held_amount 0 501",
			"update account set held_amount = -1 where id = {cash} | 'chk_account_held' | R-3 cash NONE - held_amount 0 -1, R-4 cash NONE - held_amount 0 -1",
			"update account set held_amount = held_amount + 1 where id = {main} | - | R-4 main NONE - held_amount 10001 10002",
			"update trading set status = 'CANCELLED' where id = {pendingBuy} | - | R-4 main NONE - held_amount 0 10001",
			"update stock_balance set held_quantity = held_quantity + 1 where account_id = {main} and stock_id = {stock} | - | R-5 main STOCK {stock} held_quantity 2 3",
			"update trading set account_id = {friend} where id = {pendingSell} | - | R-5 main STOCK {stock} held_quantity 0 2, R-5 friend STOCK {stock} held_quantity 2 0",
			"update trading set stock_id = {cheapStock} where id = {pendingSell} | - | R-5 main STOCK {stock} held_quantity 0 2, R-5 main STOCK {cheapStock} held_quantity 2 0",
			"update stock_balance set quantity = quantity + 1 where account_id = {main} and stock_id = {stock} | - | R-6 main STOCK {stock} quantity 4 5",
			"delete from stock_balance where account_id = {sub} | - | R-6 sub STOCK {stock} quantity 1 0",
			"update stock_balance set stock_id = {cheapStock} where account_id = {sub} | - | R-6 sub STOCK {stock} quantity 1 0, R-6 sub STOCK {cheapStock} quantity 0 1",
			"update account set status = 'DELETED' where id = {cash} | - | R-7 cash NONE - balance 0 500",
			"update account set status = 'DELETED' where id = {sub} | - | R-7 sub STOCK {stock} quantity 0 1",
			// 해지 계좌에 주문을 끼워 넣거나 돈을 묶으면 묶인 금액 검사와도 어긋남
			"insert into trading (id, account_id, stock_id, type, status, price, quantity) values (100000001, {closed}, {stock}, 'BUY', 'PENDING', 1000, 1) | - | R-4 closed NONE - held_amount 1000 0, R-7 closed ORDER 100000001 quantity 0 1",
			"update account set held_amount = 1 where id = {closed} | 'chk_account_held_within_balance' | R-3 closed NONE - held_amount 0 1, R-4 closed NONE - held_amount 0 1, R-7 closed NONE - held_amount 0 1",
			"update account set status = 'EXISTS' where id = {left} | - | R-8 left MEMBER {leftMember} open_account_rows 0 1",
			"update member set deleted_at = now() where id = {friendMember} | - | R-8 friend MEMBER {friendMember} open_account_rows 0 1, R-8 cash MEMBER {friendMember} open_account_rows 0 1",
			"update member set role = 'WITHDRAWN' where id = {friendMember} | - | R-8 friend MEMBER {friendMember} open_account_rows 0 1, R-8 cash MEMBER {friendMember} open_account_rows 0 1",
			"update transaction set balance_after = balance_after + 1 where account_id = {main} and id < {withdraw} | - | R-9 main TRANSACTION {mainDeposit} balance_after 1000000 1000001, R-9 main TRANSACTION {withdraw} balance_after 990001 990000",
			// 범위 끝의 값이 들어가도 검사가 멈추지 않고 그 줄을 보고함
			"update trading set price = 9223372036854775807 where id = {pendingBuy} | - | R-4 main NONE - held_amount 92247555426603040233 10001",
			"update transaction set balance_after = 9223372036854775807 where order_id = {buy} and type = 'FEE' | - | R-9 main TRANSACTION {buyFee} balance_after 939993 9223372036854775807, R-9 main TRANSACTION {sellAmount} balance_after 9223372036854793807 957993",
	})
	void 잔액과_보유_주식과_계좌_상태를_틀면_그_검사와_계좌만_나온다(String sql, String rejectedBy, String expected) {
		assertReported(sql, rejectedBy, expected);
	}

	@ParameterizedTest
	@CsvSource(delimiter = '|', quoteCharacter = '~', value = {
			"update account set member_id = -1 where id = {cash} | `fk_account_member` | R-10 cash NONE - member_rows 1 0",
			// 없는 계좌에 거래를 남기면 짝이 되는 시스템 기록도 없음
			"insert into transaction (id, account_id, type, amount, balance_after) values (100000001, -1, 'DEPOSIT', 0, 0) | `fk_transaction_account` | R-10 -1 TRANSACTION 100000001 account_rows 1 0, R-17 -1 TRANSACTION 100000001 system_entry_rows 1 0",
			"update transaction set counterparty_account_id = -1 where account_id = {friend} and type = 'TRANSFER_IN' | `fk_transaction_counterparty` | R-10 friend TRANSACTION {cashIn} counterparty_account_rows 1 0, R-16 friend TRANSACTION {cashIn} counterparty_account_id {main} -1",
			"update transaction set order_id = -1 where order_id = {buy} and type = 'FEE' | `fk_transaction_order` | R-10 main TRANSACTION {buyFee} order_rows 1 0, R-13 main ORDER {buy} FEE_amount -7 0, R-13 main ORDER -1 FEE_amount 0 -7",
			"update transaction set stock_transfer_id = -1 where stock_transfer_id = {paidTransfer} | `fk_transaction_stock_transfer` | R-10 main TRANSACTION {transferFee} stock_transfer_rows 1 0, R-14 main STOCK_TRANSFER {paidTransfer} FEE_amount -120 0, R-14 main STOCK_TRANSFER -1 FEE_amount 0 -120",
			// 보유 내역과 이체 줄은 계좌·종목·상대가 바뀌면 보유 수량과 이체 쌍도 어긋남
			"update stock_balance set account_id = -1 where account_id = {sub} | `fk_stock_balance_account` | R-10 -1 STOCK {stock} account_rows 1 0, R-6 sub STOCK {stock} quantity 1 0, R-6 -1 STOCK {stock} quantity 0 1",
			"update stock_balance set stock_id = -1 where account_id = {sub} | `fk_stock_balance_stock` | R-10 sub STOCK -1 stock_rows 1 0, R-6 sub STOCK {stock} quantity 1 0, R-6 sub STOCK -1 quantity 0 1",
			"update trading set account_id = -1 where id = {cancelled} | `fk_trading_account` | R-10 -1 ORDER {cancelled} account_rows 1 0",
			"update trading set stock_id = -1 where id = {cancelled} | `fk_trading_stock` | R-10 main ORDER {cancelled} stock_rows 1 0",
			"update trading set stock_transfer_id = -1 where account_id = {sub} | `fk_trading_stock_transfer` | R-10 sub STOCK_TRANSFER {freeReceived} stock_transfer_rows 1 0, R-14 sub STOCK_TRANSFER {freeReceived} pair_rows 1 0, R-14 main STOCK_TRANSFER {freeTransfer} pair_rows 1 0",
			"update system_entry set transaction_id = -1 where transaction_id = {withdraw} | `fk_system_entry_transaction` | R-10 null SYSTEM_ENTRY {withdrawEntry} transaction_rows 1 0, R-17 null SYSTEM_ENTRY {withdrawEntry} system_entry_amount 0 10000, R-17 main TRANSACTION {withdraw} system_entry_amount 10000 0",
			"update system_entry set system_account = 'NOPE' where transaction_id = {withdraw} | 'chk_system_entry_account' | R-10 main SYSTEM_ENTRY {withdrawEntry} system_account_rows 1 0, R-17 main TRANSACTION {withdraw} system_account_rows 1 0",
			"update trading set price = filled_price - 1 where id = {buy} | - | R-11 main ORDER {buy} filled_price 4999 5000",
			"update trading set price = filled_price + 1 where id = {sell} | - | R-11 main ORDER {sell} filled_price 6001 6000",
			"update trading set filled_price = 500 where id = {pendingBuy} | 'chk_trading_fill' | R-11 main ORDER {pendingBuy} filled_values 0 1",
			"update trading set trade_at = null where id = {buy} | 'chk_trading_fill' | R-11 main ORDER {buy} filled_values 2 1",
			"update trading set status = 'PENDING', filled_price = null, trade_at = null where account_id = {sub} | - | R-11 sub STOCK_TRANSFER {freeReceived} filled_rows 1 0",
			"update trading set quantity = 0 where id = {cancelled} | - | R-11 main ORDER {cancelled} quantity 1 0",
			"update trading set price = 0 where id = {cancelled} | - | R-11 main ORDER {cancelled} price 1 0",
			"update trading set filled_price = 0 where id = {buy} | - | R-11 main ORDER {buy} filled_price 1 0, R-13 main ORDER {buy} STOCK_BUY_amount 0 -50000, R-13 main ORDER {buy} FEE_amount 0 -7",
			"update trading set filled_price = 9223372036854775807 where id = {buy} | - | R-11 main ORDER {buy} filled_price 5000 9223372036854775807, R-13 main ORDER {buy} STOCK_BUY_amount -92233720368547758070 -50000, R-13 main ORDER {buy} FEE_amount -13835058055282163 -7",
			// 보유 내역의 수량을 고치면 체결·미체결 주문과의 비교도 어긋남
			"update stock_balance set quantity = 0 where account_id = {sub} | 'chk_stock_balance_quantity' | R-12 sub STOCK {stock} quantity 1 0, R-6 sub STOCK {stock} quantity 1 0",
			"update stock_balance set held_quantity = -1 where account_id = {sub} | 'chk_stock_balance_held' | R-12 sub STOCK {stock} held_quantity 0 -1, R-5 sub STOCK {stock} held_quantity 0 -1",
			"update stock_balance set held_quantity = quantity + 1 where account_id = {sub} | 'chk_stock_balance_held_within_quantity' | R-12 sub STOCK {stock} held_quantity 1 2, R-5 sub STOCK {stock} held_quantity 0 2",
			"update stock_balance set avg_price = -1 where account_id = {sub} | 'chk_stock_balance_avg_price' | R-12 sub STOCK {stock} avg_price 0 -1",
	})
	void 가리키는_값과_주문_칸과_보유_내역_칸을_틀면_그_검사와_계좌만_나온다(String sql, String rejectedBy, String expected) {
		assertReported(sql, rejectedBy, expected);
	}

	@ParameterizedTest
	@CsvSource(delimiter = '|', quoteCharacter = '~', value = {
			"update transaction set order_id = {cheapBuy} where order_id = {buy} and type = 'FEE' | - | R-13 main ORDER {buy} FEE_amount -7 0, R-13 main ORDER {cheapBuy} FEE_amount 0 -7",
			"update transaction set order_id = {friendBuy} where order_id = {buy} and type = 'STOCK_BUY' | - | R-13 main ORDER {buy} STOCK_BUY_amount -50000 0, R-13 main ORDER {friendBuy} STOCK_BUY_amount 0 -50000",
			// 기록을 다른 계좌로 옮기면 두 계좌의 합계와 이어짐도 어긋남
			"update transaction set account_id = {friend} where order_id = {buy} and type = 'STOCK_BUY' | - | R-13 main ORDER {buy} STOCK_BUY_amount -50000 0, R-13 friend ORDER {buy} STOCK_BUY_amount 0 -50000, R-1 main NONE - balance 1004771 954771, R-9 main TRANSACTION {buyFee} balance_after 989993 939993, R-1 friend NONE - balance -47100 2900, R-9 friend TRANSACTION {buyAmount} balance_after -50000 940000, R-9 friend TRANSACTION {cashIn} balance_after 943000 3000",
			"update transaction set order_id = {cancelled} where order_id = {buy} | - | R-13 main ORDER {buy} STOCK_BUY_amount -50000 0, R-13 main ORDER {buy} FEE_amount -7 0, R-13 main ORDER {cancelled} STOCK_BUY_amount 0 -50000, R-13 main ORDER {cancelled} FEE_amount 0 -7",
			"update trading set filled_price = filled_price - 1 where id = {buy} | - | R-13 main ORDER {buy} STOCK_BUY_amount -49990 -50000",
			"update transaction set type = 'STOCK_SELL' where order_id = {buy} and type = 'STOCK_BUY' | `fk_system_entry_transaction` | R-13 main ORDER {buy} STOCK_BUY_amount -50000 0, R-13 main ORDER {buy} STOCK_SELL_amount 0 -50000",
			// 시스템 기록 없이 거래 줄만 하나 더 넣어, 금액이 0이라도 줄 수로 잡는지 봄
			"insert into transaction (id, account_id, type, amount, balance_after, order_id) values (100000001, {main}, 'FEE', 0, {mainBalance}, {cheapBuy}) | - | R-13 main ORDER {cheapBuy} FEE_rows 0 1, R-17 main TRANSACTION 100000001 system_entry_rows 1 0",
			"update trading set stock_transfer_id = null where id = {paidTransfer} | - | R-14 main STOCK_TRANSFER {paidTransfer} pair_rows 1 0, R-14 friend STOCK_TRANSFER {paidReceived} pair_rows 1 0",
			"update trading set stock_transfer_id = {freeTransfer} where id = {buy} | 'chk_trading_transfer' | R-14 main STOCK_TRANSFER {freeTransfer} quantity -10 -1, R-14 main STOCK_TRANSFER {freeTransfer} account_rows 2 1, R-14 sub STOCK_TRANSFER {freeReceived} quantity -10 1",
			"update trading set quantity = quantity + 1 where account_id = {friend} and type = 'TRANSFER' | - | R-14 main STOCK_TRANSFER {paidTransfer} quantity -3 -2, R-14 friend STOCK_TRANSFER {paidReceived} quantity 2 3, R-6 friend STOCK {stock} quantity 3 2",
			"update trading set stock_id = {cheapStock} where account_id = {friend} and type = 'TRANSFER' | - | R-14 main STOCK_TRANSFER {paidTransfer} stock_id {cheapStock} {stock}, R-14 friend STOCK_TRANSFER {paidReceived} stock_id {stock} {cheapStock}, R-6 friend STOCK {stock} quantity 0 2, R-6 friend STOCK {cheapStock} quantity 3 1",
			"update trading set price = price + 1, filled_price = filled_price + 1 where account_id = {friend} and type = 'TRANSFER' | - | R-14 main STOCK_TRANSFER {paidTransfer} price 5001 5000, R-14 friend STOCK_TRANSFER {paidReceived} price 5000 5001",
			"update trading set filled_price = filled_price + 1 where account_id = {friend} and type = 'TRANSFER' | - | R-14 friend STOCK_TRANSFER {paidReceived} filled_price 5000 5001",
			"update trading set market_price = market_price + 100 where account_id = {friend} and type = 'TRANSFER' | - | R-14 main STOCK_TRANSFER {paidTransfer} market_price 6100 6000, R-14 friend STOCK_TRANSFER {paidReceived} market_price 6000 6100",
			"update trading set market_price = market_price + 100 where stock_transfer_id = {paidTransfer} | - | R-14 main STOCK_TRANSFER {paidTransfer} FEE_amount -122 -120",
			"update trading set market_price = null where stock_transfer_id = {freeTransfer} | 'chk_trading_market_price' | R-14 main STOCK_TRANSFER {freeTransfer} market_price_rows 1 0, R-14 sub STOCK_TRANSFER {freeReceived} market_price_rows 1 0",
			"update trading set account_id = {main} where account_id = {sub} and type = 'TRANSFER' | - | R-14 main STOCK_TRANSFER {freeTransfer} account_rows 2 1, R-14 main STOCK_TRANSFER {freeReceived} account_rows 2 1, R-6 main STOCK {stock} quantity 5 4, R-6 sub STOCK {stock} quantity 0 1",
			"update trading set quantity = -quantity where stock_transfer_id = {freeTransfer} | - | R-14 main STOCK_TRANSFER {freeTransfer} quantity_sign -1 1, R-14 sub STOCK_TRANSFER {freeReceived} quantity_sign 1 -1, R-6 main STOCK {stock} quantity 6 4, R-6 sub STOCK {stock} quantity -1 1",
			// 수수료 줄을 지우면 잔액 합계도 어긋남
			"delete from system_entry where transaction_id = {transferFee}; delete from transaction where id = {transferFee} | - | R-14 main STOCK_TRANSFER {paidTransfer} FEE_amount -120 0, R-1 main NONE - balance 954891 954771, R-2 main TRANSACTION {cashOut} balance 954891 954771",
			"update transaction set account_id = {friend} where id = {transferFee} | - | R-14 main STOCK_TRANSFER {paidTransfer} FEE_amount -120 0, R-14 friend STOCK_TRANSFER {paidTransfer} FEE_amount 0 -120, R-1 main NONE - balance 954891 954771, R-2 main TRANSACTION {cashOut} balance 954891 954771, R-1 friend NONE - balance 2780 2900, R-2 friend TRANSACTION {transferFee} balance 954771 2900, R-9 friend TRANSACTION {transferFee} balance_after 2780 954771",
			"update transaction set amount = -amount where id = {transferFee} | `fk_system_entry_transaction` | R-14 main STOCK_TRANSFER {paidTransfer} FEE_amount -120 120, R-1 main NONE - balance 955011 954771, R-9 main TRANSACTION {transferFee} balance_after 955011 954771, R-17 main TRANSACTION {transferFee} system_entry_amount -120 120, R-18 null NONE - total_amount 0 240",
			// 잔액과 시스템 기록까지 맞춰 놓은 1원 많은 수수료
			"delete from system_entry where transaction_id = {transferFee}; update transaction set amount = amount - 1, balance_after = balance_after - 1 where id = {transferFee};"
					+ " update account set balance = balance - 1 where id = {main}; insert into system_entry (id, transaction_id, transaction_type, transaction_amount, system_account, created_at)"
					+ " values (100000001, {transferFee}, 'FEE', -121, 'FEE_INCOME', now()) | - | R-14 main STOCK_TRANSFER {paidTransfer} FEE_amount -120 -121",
			"insert into transaction (id, account_id, type, amount, balance_after, stock_transfer_id) values (100000001, {main}, 'FEE', -1, {mainBalance} - 1, {freeTransfer}) | - | R-14 main STOCK_TRANSFER {freeTransfer} FEE_amount 0 -1, R-1 main NONE - balance 954770 954771, R-2 main TRANSACTION 100000001 balance 954770 954771, R-17 main TRANSACTION 100000001 system_entry_amount 1 0, R-18 null NONE - total_amount 0 -1",
			"update trading set market_price = 0 where stock_transfer_id = {paidTransfer}; insert into transaction (id, account_id, type, amount, balance_after, stock_transfer_id)"
					+ " values (100000001, {main}, 'FEE', 0, {mainBalance}, {paidTransfer}) | - | R-14 main STOCK_TRANSFER {paidTransfer} FEE_rows 1 2, R-17 main TRANSACTION 100000001 system_entry_rows 1 0",
			"delete from transaction where account_id = {friend} and type = 'TRANSFER_IN' | - | R-16 main TRANSACTION {cashOut} pair_rows 1 0, R-1 friend NONE - balance -100 2900, R-9 friend TRANSACTION {friendBuyAmount} balance_after -100 2900, R-18 null NONE - total_amount 0 -3000",
			"update transaction set cash_transfer_id = 'x' where account_id = {friend} and type = 'TRANSFER_IN' | - | R-16 main TRANSACTION {cashOut} pair_rows 1 0, R-16 friend TRANSACTION {cashIn} pair_rows 1 0",
			"update transaction set amount = amount + 1 where account_id = {friend} and type = 'TRANSFER_IN' | - | R-16 main TRANSACTION {cashOut} amount -3001 -3000, R-16 friend TRANSACTION {cashIn} amount 3000 3001, R-1 friend NONE - balance 2901 2900, R-9 friend TRANSACTION {cashIn} balance_after 3001 3000, R-18 null NONE - total_amount 0 1",
			"update transaction set counterparty_account_id = null where account_id = {friend} and type = 'TRANSFER_IN' | 'chk_transaction_cause' | R-16 friend TRANSACTION {cashIn} counterparty_account_id {main} null",
			"update transaction set counterparty_account_id = {cash} where account_id = {friend} and type = 'TRANSFER_IN' | - | R-16 friend TRANSACTION {cashIn} counterparty_account_id {main} {cash}",
			"update transaction set amount = -amount where cash_transfer_id is not null | - | R-16 main TRANSACTION {cashOut} amount_sign -1 1, R-16 friend TRANSACTION {cashIn} amount_sign 1 -1, R-1 main NONE - balance 960771 954771, R-9 main TRANSACTION {cashOut} balance_after 960891 954891, R-1 friend NONE - balance -3100 2900, R-9 friend TRANSACTION {cashIn} balance_after -3000 3000",
			"update transaction set type = 'TRANSFER_OUT' where type = 'TRANSFER_IN' and account_id = {friend} | uk_transaction_cash_transfer | R-16 main TRANSACTION {cashOut} TRANSFER_OUT_rows 1 2, R-16 friend TRANSACTION {cashIn} TRANSFER_OUT_rows 1 2, R-16 friend TRANSACTION {cashIn} amount_sign -1 1",
			"delete from system_entry where transaction_id = {withdraw} | - | R-17 main TRANSACTION {withdraw} system_entry_amount 10000 0, R-18 null NONE - total_amount 0 -10000",
			"update system_entry set transaction_amount = transaction_amount + 1 where transaction_id = {withdraw} | `fk_system_entry_transaction` | R-17 main TRANSACTION {withdraw} system_entry_amount 10000 9999, R-18 null NONE - total_amount 0 -1",
			"update system_entry set system_account = 'FEE_INCOME' where transaction_id = {withdraw} | 'chk_system_entry_account' | R-17 main TRANSACTION {withdraw} system_account_rows 1 0",
			"insert into system_entry (id, transaction_id, transaction_type, transaction_amount, system_account, created_at) values (100000001, {withdraw}, 'WITHDRAW', -10000, 'EXTERNAL_CASH', now()) | uk_system_entry_transaction | R-17 main TRANSACTION {withdraw} system_entry_amount 10000 20000, R-18 null NONE - total_amount 0 10000",
			"insert into system_entry (id, transaction_id, transaction_type, transaction_amount, system_account, created_at) values (100000001, {withdraw}, 'WITHDRAW', 0, 'EXTERNAL_CASH', now()) | uk_system_entry_transaction | R-17 main TRANSACTION {withdraw} system_entry_rows 1 2",
			"insert into system_entry (id, transaction_id, transaction_type, transaction_amount, system_account, created_at)"
					+ " select 100000001, id, type, amount, 'EXTERNAL_CASH', now() from transaction where type = 'TRANSFER_IN' and account_id = {friend} | 'chk_system_entry_account' | R-17 friend TRANSACTION {cashIn} system_entry_amount 0 -3000, R-18 null NONE - total_amount 0 -3000",
			// 잔액과 시스템 기록까지 맞춰 넣은 반대 부호의 입금과 출금
			"insert into transaction (id, account_id, type, amount, balance_after) values (100000001, {cash}, 'DEPOSIT', -5, 495); update account set balance = 495 where id = {cash};"
					+ " insert into system_entry (id, transaction_id, transaction_type, transaction_amount, system_account, created_at) values (100000001, 100000001, 'DEPOSIT', -5, 'EXTERNAL_CASH', now()) | - | R-17 cash TRANSACTION 100000001 system_entry_amount -5 5",
			"insert into transaction (id, account_id, type, amount, balance_after) values (100000001, {cash}, 'WITHDRAW', 5, 505); update account set balance = 505 where id = {cash};"
					+ " insert into system_entry (id, transaction_id, transaction_type, transaction_amount, system_account, created_at) values (100000001, 100000001, 'WITHDRAW', 5, 'EXTERNAL_CASH', now()) | - | R-17 cash TRANSACTION 100000001 system_entry_amount 5 -5",
	})
	void 짝이_되는_기록을_틀면_그_검사와_계좌만_나온다(String sql, String rejectedBy, String expected) {
		assertReported(sql, rejectedBy, expected);
	}

	private void assertReported(String sql, String rejectedBy, String expected) {
		String rejection = transactionTemplate.execute(status -> {
			status.setRollbackOnly();
			return inject(jdbcTemplate, sql);
		});
		if (rejectedBy.equals("-"))
			assertThat(rejection).isEmpty();
		else
			assertThat(rejection).contains(rejectedBy);

		assertThat(inject(copy, sql)).isEmpty();
		assertThat(mismatchesInCopy().stream().map(this::described))
				.containsExactlyInAnyOrder(filled(expected).split(", "));
	}

	// 거절한 제약이 적힌 오류 문구. 모두 들어가면 빈 문자열
	private String inject(JdbcTemplate target, String sql) {
		try {
			for (String statement : sql.split("; ")) {
				assertThat(target.update(filled(statement))).as(statement).isPositive();
			}
			return "";
		} catch (DataAccessException e) {
			return e.getMostSpecificCause().getMessage();
		}
	}

	private String filled(String text) {
		for (Map<String, Long> ids : List.of(accounts, others))
			for (Map.Entry<String, Long> id : ids.entrySet())
				text = text.replace("{" + id.getKey() + "}", String.valueOf(id.getValue()));
		return text;
	}

	private String described(Mismatch mismatch) {
		String account = accounts.entrySet().stream()
				.filter(entry -> entry.getValue().equals(mismatch.accountId()))
				.map(Map.Entry::getKey).findFirst().orElse(String.valueOf(mismatch.accountId()));
		Subject subject = mismatch.subject();
		return String.join(" ", mismatch.checkId(), account, subject.kind().name(), subject.id() == null ? "-" : subject.id().toString(),
				mismatch.field(), String.valueOf(mismatch.expected()), String.valueOf(mismatch.actual()));
	}

	private List<Mismatch> mismatchesInCopy() {
		return new ReconciliationService(copy).findMismatches().stream().flatMap(result -> result.mismatches().stream()).toList();
	}

	private static String columnsOf(String table) {
		return table.equals("system_entry") ? ENTRY_COLUMNS : "*";
	}

	private void makeLedger() throws Exception {
		Member member = saveMember();
		Member friendMember = saveMember();
		Member leftMember = saveMember();
		Account main = saveAccount(member, 1_000_000);
		Account sub = saveAccount(member);
		Account closed = saveAccount(member, 2_000);
		Account friend = saveAccount(friendMember);
		Account cash = saveAccount(friendMember, 500);
		Account left = saveAccount(leftMember);
		Stock stock = saveStock(5_000);
		Stock cheapStock = saveStock(100);
		accounts.putAll(Map.of("main", main.getId(), "sub", sub.getId(), "closed", closed.getId(),
				"friend", friend.getId(), "cash", cash.getId(), "left", left.getId()));
		others.putAll(Map.of("friendMember", friendMember.getId(), "leftMember", leftMember.getId(), "stock", stock.getId(), "cheapStock", cheapStock.getId()));

		withdraw(member, main, 10_000);
		others.put("withdraw", jdbcTemplate.queryForObject("select max(id) from transaction", Long.class));
		others.put("buy", order("buy", member, main, stock, 5_000, 10));
		others.put("sell", order("sell", member, main, stock, 6_000, 3));
		mockMvc.perform(as(saveAdmin(), put("/admin/stocks/" + stock.getId() + "/price"))
				.contentType("application/json").content("{\"price\":6000}")).andExpect(status().isOk());
		// 대금이 작아 수수료가 0원인 체결
		others.put("cheapBuy", order("buy", member, main, cheapStock, 100, 1));
		others.put("pendingBuy", order("buy", member, main, stock, 1_000, 10));
		others.put("pendingSell", order("sell", member, main, stock, 9_000, 2));
		others.put("cancelled", cancelledOrder(member, main, stock));

		postJson("/api/transactions/" + main.getId() + "/transfer/" + friend.getId(), member,
				Map.of("amount", 3_000, "accountPassword", ACCOUNT_PASSWORD)).andExpect(status().isOk());
		others.put("friendBuy", order("buy", friendMember, friend, cheapStock, 100, 1));
		others.put("freeTransfer", transferStock(member, main, sub, stock, 1));
		others.put("paidTransfer", transferStock(member, main, friend, stock, 2));

		// 주문했다 취소한 이력이 남은 채 해지한 계좌
		cancelledOrder(member, closed, stock);
		withdraw(member, closed, 2_000);
		mockMvc.perform(as(member, delete("/api/accounts/" + closed.getId()))).andExpect(status().isOk());
		mockMvc.perform(as(leftMember, delete("/api/auth/sign-out"))).andExpect(status().isOk());
		putId("transferFee", "transaction where stock_transfer_id = {paidTransfer}");
		putId("mainDeposit", "transaction where account_id = {main} and type = 'DEPOSIT'");
		putId("cashDeposit", "transaction where account_id = {cash}");
		putId("buyAmount", "transaction where order_id = {buy} and type = 'STOCK_BUY'");
		putId("buyFee", "transaction where order_id = {buy} and type = 'FEE'");
		putId("sellAmount", "transaction where order_id = {sell} and type = 'STOCK_SELL'");
		putId("friendBuyAmount", "transaction where order_id = {friendBuy}");
		putId("cashOut", "transaction where account_id = {main} and type = 'TRANSFER_OUT'");
		putId("cashIn", "transaction where account_id = {friend} and type = 'TRANSFER_IN'");
		putId("withdrawEntry", "system_entry where transaction_id = {withdraw}");
		putId("freeReceived", "trading where stock_transfer_id = {freeTransfer} and quantity > 0");
		putId("paidReceived", "trading where stock_transfer_id = {paidTransfer} and quantity > 0");
		others.put("mainBalance", balanceOf(main));
	}

	private void putId(String name, String from) {
		others.put(name, jdbcTemplate.queryForObject("select id from " + filled(from), Long.class));
	}

	private long order(String side, Member member, Account account, Stock stock, long price, int quantity) throws Exception {
		String body = postJson("/api/stocks/" + side, member, Map.of("accountId", account.getId(), "stockId", stock.getId(),
				"price", price, "quantity", quantity, "accountPassword", ACCOUNT_PASSWORD))
				.andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
		return objectMapper.readTree(body).get("id").asLong();
	}

	private long cancelledOrder(Member member, Account account, Stock stock) throws Exception {
		long orderId = order("buy", member, account, stock, 1_000, 1);
		mockMvc.perform(as(member, delete("/api/stocks/" + account.getId() + "/orders/" + orderId))).andExpect(status().isOk());
		return orderId;
	}

	private void withdraw(Member member, Account account, long amount) throws Exception {
		postJson("/api/transactions/withdrawal", member,
				Map.of("accountId", account.getId(), "amount", amount, "accountPassword", ACCOUNT_PASSWORD)).andExpect(status().isOk());
	}

	// 보낸 쪽 이체 기록의 ID
	private long transferStock(Member member, Account from, Account to, Stock stock, int quantity) throws Exception {
		postJson("/api/stocks/transfer", member, Map.of("senderAccountId", from.getId(), "receiverAccountId", to.getId(),
				"stockId", stock.getId(), "quantity", quantity, "accountPassword", ACCOUNT_PASSWORD)).andExpect(status().isOk());
		return jdbcTemplate.queryForObject("select max(stock_transfer_id) from trading", Long.class);
	}
}
