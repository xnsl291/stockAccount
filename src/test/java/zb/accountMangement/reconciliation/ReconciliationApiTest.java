package zb.accountMangement.reconciliation;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;
import zb.accountMangement.account.model.entity.Account;
import zb.accountMangement.member.model.entity.Member;
import zb.accountMangement.support.ApiTest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 관리자가 대사를 돌리고 저장된 결과를 다시 보는 API
 */
class ReconciliationApiTest extends ApiTest {

	@Autowired
	JdbcTemplate jdbcTemplate;

	@Test
	void 관리자가_대사를_돌리면_불일치가_저장되고_같은_결과를_다시_본다() throws Exception {
		Member admin = saveAdmin();
		Account account = saveAccount(saveMember(), 10_000);
		jdbcTemplate.update("update account set balance = balance + 1 where id = ?", account.getId());
		JsonNode result;
		try {
			result = readJson(mockMvc.perform(as(admin, post("/admin/reconciliations")))
					.andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
		} finally {
			jdbcTemplate.update("update account set balance = balance - 1 where id = ?", account.getId());
		}

		JsonNode run = result.get("run");
		assertThat(run.get("status").asText()).isEqualTo("SUCCESS");
		assertThat(run.get("requestedBy").asLong()).isEqualTo(admin.getId());
		assertThat(run.get("errorMessage").isNull()).isTrue();
		JsonNode checks = result.get("checks");
		JsonNode mismatches = result.get("mismatches");
		assertThat(checks.size()).isEqualTo(run.get("checkCount").asInt()).isPositive();
		long totalSum = 0;
		for (int i = 0; i < checks.size(); i++) {
			String checkId = checks.get(i).get("checkId").asText();
			long total = checks.get(i).get("total").asLong();
			totalSum += total;
			assertThat(countOf(mismatches, checkId))
					.as("다른 테스트가 남긴 불일치로 %s가 잘리면 이 계좌가 빠져도 통과하므로 잘리지 않아야 함", checkId)
					.isEqualTo(total);
		}
		assertThat(run.get("mismatchCount").asLong()).isEqualTo(totalSum);
		assertThat(mismatchesOf(mismatches, account)).containsExactly("R-1 balance 10000 10001", "R-2 balance 10000 10001");

		mockMvc.perform(as(admin, get("/admin/reconciliations/" + run.get("id").asLong())))
				.andExpect(status().isOk())
				.andExpect(response -> assertThat(readJson(response.getResponse().getContentAsString())).isEqualTo(result));
		assertThat(jdbcTemplate.queryForObject("select count(*) from reconciliation_mismatch where run_id = ? and account_id = ?",
				Long.class, run.get("id").asLong(), account.getId())).isEqualTo(2);
	}

	// 실패를 "불일치 0건"으로 남기면 장부가 맞다고 믿게 되므로 실패한 실행으로 따로 남김
	@Test
	void 검사_SQL이_실패하면_실패한_실행을_남기고_오류로_응답한다() throws Exception {
		Member admin = saveAdmin();
		long lastId = lastRunId();
		jdbcTemplate.execute("rename table system_entry to system_entry_gone");
		try {
			mockMvc.perform(as(admin, post("/admin/reconciliations")))
					.andExpect(status().isInternalServerError())
					.andExpect(jsonPath("$.code").value("RECONCILIATION_FAILED"));
		} finally {
			jdbcTemplate.execute("rename table system_entry_gone to system_entry");
		}

		long failedId = lastRunId();
		assertThat(failedId).isGreaterThan(lastId);
		mockMvc.perform(as(admin, get("/admin/reconciliations/" + failedId)))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.run.status").value("FAILED"))
				.andExpect(jsonPath("$.run.requestedBy").value(admin.getId()))
				.andExpect(jsonPath("$.run.checkCount").doesNotExist())
				.andExpect(jsonPath("$.run.mismatchCount").doesNotExist())
				.andExpect(jsonPath("$.run.errorMessage").value(containsString("system_entry")))
				.andExpect(jsonPath("$.checks.length()").value(0))
				.andExpect(jsonPath("$.mismatches.length()").value(0));
	}

	@Test
	void 실행_목록은_최근_실행부터_페이지로_본다() throws Exception {
		Member admin = saveAdmin();
		long first = runId(admin);
		long second = runId(admin);

		mockMvc.perform(as(admin, get("/admin/reconciliations").param("page", "0").param("size", "2")))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.size").value(2))
				.andExpect(jsonPath("$.content.length()").value(2))
				.andExpect(jsonPath("$.content[0].id").value(second))
				.andExpect(jsonPath("$.content[0].status").value("SUCCESS"))
				.andExpect(jsonPath("$.content[1].id").value(first));
		mockMvc.perform(as(admin, get("/admin/reconciliations").param("page", "1").param("size", "1")))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.content[0].id").value(first));
		mockMvc.perform(as(admin, get("/admin/reconciliations").param("size", "101")))
				.andExpect(status().isBadRequest());
		mockMvc.perform(as(admin, get("/admin/reconciliations/" + Long.MAX_VALUE)))
				.andExpect(status().isNotFound())
				.andExpect(jsonPath("$.code").value("RECONCILIATION_RUN_NOT_EXIST"));
	}

	@Test
	void 관리자가_아니면_대사를_돌리거나_결과를_보지_못한다() throws Exception {
		Member member = saveMember();
		long lastId = lastRunId();

		mockMvc.perform(as(member, post("/admin/reconciliations"))).andExpect(status().isForbidden());
		mockMvc.perform(as(member, get("/admin/reconciliations"))).andExpect(status().isForbidden());
		mockMvc.perform(as(member, get("/admin/reconciliations/" + Math.max(lastId, 1)))).andExpect(status().isForbidden());

		assertThat(lastRunId()).isEqualTo(lastId);
	}

	private long runId(Member admin) throws Exception {
		String body = mockMvc.perform(as(admin, post("/admin/reconciliations")))
				.andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
		return readJson(body).get("run").get("id").asLong();
	}

	private long lastRunId() {
		return jdbcTemplate.queryForObject("select coalesce(max(id), 0) from reconciliation_run", Long.class);
	}

	private JsonNode readJson(String body) {
		return objectMapper.readTree(body);
	}

	private static long countOf(JsonNode mismatches, String checkId) {
		long count = 0;
		for (int i = 0; i < mismatches.size(); i++)
			if (mismatches.get(i).get("checkId").asText().equals(checkId))
				count++;
		return count;
	}

	private static List<String> mismatchesOf(JsonNode mismatches, Account account) {
		List<String> found = new ArrayList<>();
		for (int i = 0; i < mismatches.size(); i++) {
			JsonNode mismatch = mismatches.get(i);
			if (mismatch.get("accountId").asLong() == account.getId())
				found.add(String.join(" ", mismatch.get("checkId").asText(), mismatch.get("field").asText(),
						mismatch.get("expected").asText(), mismatch.get("actual").asText()));
		}
		return found;
	}
}
