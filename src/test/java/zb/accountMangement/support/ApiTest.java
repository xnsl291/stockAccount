package zb.accountMangement.support;

import tools.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.function.IntFunction;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import zb.accountMangement.account.model.entity.Account;
import zb.accountMangement.account.repository.AccountRepository;
import zb.accountMangement.common.auth.JwtTokenProvider;
import zb.accountMangement.common.exception.CustomException;
import zb.accountMangement.common.type.RoleType;
import zb.accountMangement.member.model.VerificationPurpose;
import zb.accountMangement.member.model.entity.Member;
import zb.accountMangement.member.repository.MemberRepository;
import zb.accountMangement.reconciliation.model.CheckResult;
import zb.accountMangement.reconciliation.model.Mismatch;
import zb.accountMangement.reconciliation.service.ReconciliationService;
import zb.accountMangement.stock.model.entity.Stock;
import zb.accountMangement.stock.repository.StockRepository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 로그인한 회원으로 API를 호출하는 테스트의 공통 부모 클래스
 */
public abstract class ApiTest extends IntegrationTest {

	protected static final String ACCOUNT_PASSWORD = "1234";

	private static final Pattern CODE = Pattern.compile("\\[(\\d+)]");

	@Autowired
	protected MockMvc mockMvc;
	@Autowired
	protected ObjectMapper objectMapper;
	@Autowired
	protected MemberRepository memberRepository;
	@Autowired
	protected AccountRepository accountRepository;
	@Autowired
	protected JwtTokenProvider jwtTokenProvider;
	@Autowired
	protected StockRepository stockRepository;
	@Autowired
	private ReconciliationService reconciliationService;

	protected Member saveMember() {
		return memberRepository.save(Member.builder()
				.name("tester")
				.phoneNumber(randomPhone())
				.password(passwordEncoder.encode("password123"))
				.build());
	}

	protected Account saveAccount(Member owner) {
		return accountRepository.save(Account.builder()
				.memberId(owner.getId())
				.accountNumber(String.valueOf(ThreadLocalRandom.current().nextLong(10_000_000_000_000L, 100_000_000_000_000L)))
				.password(passwordEncoder.encode(ACCOUNT_PASSWORD))
				.build());
	}

	protected Account saveAccount(Member owner, long balance) throws Exception {
		Account account = saveAccount(owner);
		postJson("/api/transactions/deposit", owner, Map.of("accountId", account.getId(), "amount", balance))
				.andExpect(status().isOk());
		return account;
	}

	/**
	 * 이 계좌들에 대사 불일치가 하나도 없음. 테스트 DB는 테스트끼리 같이 쓰고 비우지 않으므로 다른 계좌의 불일치는 보지 않음
	 */
	protected void assertNoMismatches(Account... accounts) {
		List<Long> ids = Arrays.stream(accounts).map(Account::getId).toList();
		List<CheckResult> results = reconciliationService.findMismatches();
		assertThat(results)
				.as("다른 테스트가 남긴 불일치로 결과가 잘리면 이 계좌가 빠져도 통과하므로 잘리지 않아야 함")
				.allMatch(result -> result.total() == result.mismatches().size());
		List<Mismatch> mine = results.stream().flatMap(result -> result.mismatches().stream())
				.filter(mismatch -> mismatch.accountId() != null && ids.contains(mismatch.accountId()))
				.toList();
		assertThat(mine).isEmpty();
	}

	protected long balanceOf(Account account) {
		return accountRepository.findById(account.getId()).orElseThrow().getBalance();
	}

	protected int passwordFailCountOf(Account account) {
		return accountRepository.findById(account.getId()).orElseThrow().getPasswordFailCount();
	}

	protected void changeAccountPassword(Account account, String newPassword) {
		Account saved = accountRepository.findById(account.getId()).orElseThrow();
		saved.setPassword(passwordEncoder.encode(newPassword));
		accountRepository.save(saved);
	}

	// 같은 요청 본문에서 계좌 비밀번호만 바꾼 사본
	protected static Map<String, Object> withPassword(Map<String, Object> body, String password) {
		Map<String, Object> copy = new HashMap<>(body);
		copy.put("accountPassword", password);
		return copy;
	}

	protected ResultActions postJson(String url, Member loginMember, Map<String, Object> body) throws Exception {
		return postJson(url, loginMember, UUID.randomUUID().toString(), body);
	}

	protected ResultActions postJson(String url, Member loginMember, String idempotencyKey, Map<String, Object> body) throws Exception {
		return mockMvc.perform(as(loginMember, post(url))
				.header("Idempotency-Key", idempotencyKey)
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(body)));
	}

	protected MockHttpServletRequestBuilder as(Member loginMember, MockHttpServletRequestBuilder request) {
		String accessToken = jwtTokenProvider.generateToken(loginMember.getId(), loginMember.getRole()).getAccessToken();
		return request.header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken);
	}

	protected Member saveAdmin() {
		return memberRepository.save(Member.builder()
				.name("admin")
				.phoneNumber(randomPhone())
				.password(passwordEncoder.encode("password123"))
				.role(RoleType.ADMIN)
				.build());
	}

	protected Stock saveStock(long currentPrice) {
		return stockRepository.save(Stock.builder()
				.code(String.format("%06d", ThreadLocalRandom.current().nextInt(1_000_000)))
				.name("테스트전자")
				.currentPrice(currentPrice)
				.build());
	}

	/**
	 * 인증번호를 보내고, 가짜 문자 발송기에 넘어간 문자에서 인증번호를 꺼냄
	 */
	protected String sendCode(String phone) throws Exception {
		sendCodeRequest(phone, randomIp()).andExpect(status().isOk());
		ArgumentCaptor<String> text = ArgumentCaptor.forClass(String.class);
		verify(smsSender, atLeastOnce()).send(eq(phone), text.capture());
		Matcher matcher = CODE.matcher(text.getValue());
		assertThat(matcher.find()).isTrue();
		return matcher.group(1);
	}

	protected ResultActions sendCodeRequest(String phone, String ip) throws Exception {
		return mockMvc.perform(post("/api/auth/send-code")
				.with(fromIp(ip))
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("phoneNumber", phone))));
	}

	protected ResultActions verifyPhone(String phone, String code, VerificationPurpose purpose) throws Exception {
		return mockMvc.perform(post("/api/auth/verify-phone")
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("phoneNumber", phone, "verificationCode", code, "purpose", purpose))));
	}

	protected String randomPhone() {
		return "010" + ThreadLocalRandom.current().nextInt(10_000_000, 100_000_000);
	}

	/**
	 * 여러 스레드가 같은 순간에 작업을 시작하게 한 뒤 결과를 모음. 업무 규칙에 걸려 거절된 작업의 결과는 null
	 */
	protected <T> List<T> runConcurrently(int threads, IntFunction<Callable<T>> taskOf) throws Exception {
		ExecutorService executor = Executors.newFixedThreadPool(threads);
		CountDownLatch start = new CountDownLatch(1);
		List<Future<T>> futures = new ArrayList<>();
		for (int i = 0; i < threads; i++) {
			Callable<T> task = taskOf.apply(i);
			futures.add(executor.submit(() -> {
				start.await();
				try {
					return task.call();
				} catch (CustomException e) {
					return null;
				}
			}));
		}
		start.countDown();
		List<T> results = new ArrayList<>();
		for (Future<T> future : futures)
			results.add(future.get(30, TimeUnit.SECONDS));
		executor.shutdown();
		return results;
	}
}
