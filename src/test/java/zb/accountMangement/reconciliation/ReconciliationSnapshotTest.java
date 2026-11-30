package zb.accountMangement.reconciliation;

import java.sql.Connection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import zb.accountMangement.account.model.entity.Account;
import zb.accountMangement.member.model.entity.Member;
import zb.accountMangement.reconciliation.model.CheckResult;
import zb.accountMangement.reconciliation.model.Mismatch;
import zb.accountMangement.reconciliation.service.ReconciliationService;
import zb.accountMangement.stock.model.entity.Stock;
import zb.accountMangement.support.ApiTest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 검사 전부가 시작한 순간의 장부 하나만 보는지
 */
class ReconciliationSnapshotTest extends ApiTest {

	@Autowired
	JdbcTemplate jdbcTemplate;
	@Autowired
	DataSource dataSource;
	@Autowired
	TransactionTemplate transactionTemplate;
	@Autowired
	ReconciliationService reconciliationService;

	// 거래·주문 쪽 검사를 앞두고 시스템 기록 테이블에서 멈춰 세운 사이에 값을 틀어 커밋함.
	// 이미 열린 쓰기 트랜잭션 안에서 불러도 따로 여는 읽기 전용 트랜잭션이어야 함
	@Test
	void 검사_사이에_커밋된_변경은_이번_검사에_보이지_않고_다음_검사에_보인다() throws Exception {
		Account account = accountWithFilledOrder();
		ExecutorService executor = Executors.newSingleThreadExecutor();
		try {
			Future<List<CheckResult>> running;
			Map<String, Object> transaction;
			try (Connection blocker = dataSource.getConnection()) {
				blocker.createStatement().execute("lock tables system_entry write");
				try {
					running = executor.submit(() -> transactionTemplate.execute(status -> reconciliationService.findMismatches()));
					transaction = awaitBlockedTransaction();
					jdbcTemplate.update("update trading set price = filled_price - 1 where account_id = ?", account.getId());
				} finally {
					blocker.createStatement().execute("unlock tables");
				}
			}

			assertThat(checksOf(running.get(30, TimeUnit.SECONDS), account)).isEmpty();
			assertThat(checksOf(reconciliationService.findMismatches(), account)).containsExactly("R-11");
			assertThat(transaction).containsEntry("read_only", 1L).containsEntry("isolation", "REPEATABLE READ");
		} finally {
			executor.shutdownNow();
			jdbcTemplate.update("update trading set price = filled_price where account_id = ?", account.getId());
		}
	}

	@Test
	void 검사_SQL이_실패하면_불일치가_없는_것으로_돌려주지_않는다() {
		jdbcTemplate.execute("rename table system_entry to system_entry_gone");
		try {
			assertThatThrownBy(() -> reconciliationService.findMismatches()).isInstanceOf(DataAccessException.class);
		} finally {
			jdbcTemplate.execute("rename table system_entry_gone to system_entry");
		}
	}

	private Account accountWithFilledOrder() throws Exception {
		Member member = saveMember();
		Account account = saveAccount(member, 100_000);
		Stock stock = saveStock(1_000);
		postJson("/api/stocks/buy", member, Map.of("accountId", account.getId(), "stockId", stock.getId(),
				"price", 1_000, "quantity", 10, "accountPassword", ACCOUNT_PASSWORD)).andExpect(status().isOk());
		return account;
	}

	private Map<String, Object> awaitBlockedTransaction() throws InterruptedException {
		for (int i = 0; i < 300; i++) {
			List<Map<String, Object>> blocked = jdbcTemplate.queryForList(
					"select cast(t.trx_is_read_only as signed) as read_only, t.trx_isolation_level as isolation"
							+ " from information_schema.innodb_trx t join information_schema.processlist p on p.id = t.trx_mysql_thread_id"
							+ " where p.state = 'Waiting for table metadata lock'");
			if (!blocked.isEmpty())
				return blocked.get(0);
			Thread.sleep(100);
		}
		throw new AssertionError("30초 안에 검사가 잠긴 테이블에서 멈추지 않음");
	}

	private static List<String> checksOf(List<CheckResult> results, Account account) {
		assertThat(results)
				.as("다른 테스트가 남긴 불일치로 결과가 잘리면 이 계좌가 빠져도 통과하므로 잘리지 않아야 함")
				.allMatch(result -> result.total() == result.mismatches().size());
		return results.stream().flatMap(result -> result.mismatches().stream())
				.filter(mismatch -> account.getId().equals(mismatch.accountId())).map(Mismatch::checkId).toList();
	}
}
