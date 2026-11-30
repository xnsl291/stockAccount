package zb.accountMangement.common.type;

import lombok.AllArgsConstructor;
import lombok.Getter;
import org.springframework.http.HttpStatus;

@Getter
@AllArgsConstructor
public enum ErrorCode {
    INVALID_ARGUMENT(HttpStatus.BAD_REQUEST,"입력값이 올바르지 않습니다"),
    AMOUNT_OUT_OF_RANGE(HttpStatus.BAD_REQUEST,"처리할 수 있는 금액 범위를 넘었습니다."),
    INTERNAL_SERVER_ERROR(HttpStatus.INTERNAL_SERVER_ERROR,"일시적인 오류가 발생했습니다. 잠시 후 다시 시도해 주세요."),
    CONCURRENT_REQUEST(HttpStatus.CONFLICT,"동시에 처리 중인 요청이 있습니다. 잠시 후 다시 시도해 주세요."),
    //jwt
    INVALID_TOKEN(HttpStatus.UNAUTHORIZED,"토큰이 유효하지 않습니다."),
    EXPIRED_TOKEN(HttpStatus.UNAUTHORIZED,"만료된 토큰입니다."),
    FAILED_VALIDATION(HttpStatus.UNAUTHORIZED,"인증에 실패하였습니다"),
    ACCESS_DENIED(HttpStatus.FORBIDDEN,"접근 권한이 없습니다."),

    // user
    INVALID_NAME_FORMAT(HttpStatus.BAD_REQUEST,"입력값의 형식이 올바르지 않습니다."),
    MEMBER_NOT_EXIST(HttpStatus.NOT_FOUND,"해당 사용자가 존재하지 않습니다."),
    WITHDRAWN_MEMBER(HttpStatus.NOT_FOUND,"탈퇴한 사용자입니다."),
    PENDING_MEMBER(HttpStatus.NOT_FOUND,"사용이 정지된 계정입니다."),
    DUPLICATED_PHONE_NUMBER(HttpStatus.BAD_REQUEST,"이미 등록된 핸드폰 번호입니다."),

    UNMATCHED_MEMBER(HttpStatus.BAD_REQUEST,"사용자 정보가 일치하지 않습니다."),
    UNMATCHED_PASSWORD(HttpStatus.BAD_REQUEST,"비밀번호가 일치하지 않습니다."),
    UNMATCHED_VERIFICATION_CODE(HttpStatus.BAD_REQUEST,"인증 코드가 일치하지 않습니다."),
    VERIFICATION_CODE_NOT_EXIST(HttpStatus.BAD_REQUEST,"인증 코드가 만료되었거나 발송되지 않았습니다."),
    UNVERIFIED_PHONE_NUMBER(HttpStatus.BAD_REQUEST,"핸드폰 인증이 필요합니다."),
    TOO_MANY_SMS_REQUESTS(HttpStatus.TOO_MANY_REQUESTS,"인증 요청이 너무 많습니다. 잠시 후 다시 시도해 주세요."),
    MISMATCHED_USER_ID(HttpStatus.BAD_REQUEST,"토큰정보와 사용자의 정보가 일치하지 않습니다"),

    //account
    ACCOUNT_NOT_EXIST(HttpStatus.NOT_FOUND,"계좌 정보가 존재하지 않습니다."),
    DELETED_ACCOUNT(HttpStatus.NOT_FOUND,"삭제된 계좌입니다."),
    PENDING_ACCOUNT(HttpStatus.BAD_REQUEST,"거래정지된 계좌입니다."),
    EXCEED_BALANCE(HttpStatus.BAD_REQUEST,"잔액을 초과할 수 없습니다"),
    INVALID_ACCOUNT(HttpStatus.BAD_REQUEST,"거래할 수 없는 계좌 입니다."),
    SAME_ACCOUNT_TRANSFER(HttpStatus.BAD_REQUEST,"같은 계좌로는 보낼 수 없습니다."),
    IDEMPOTENCY_KEY_REUSED(HttpStatus.CONFLICT,"다른 요청에 이미 사용한 Idempotency-Key 입니다."),
    DUPLICATED_ACCOUNT_NUMBER(HttpStatus.CONFLICT,"계좌번호가 겹쳐 개설하지 못했습니다. 다시 시도해 주세요."),

    MISMATCH_ACCOUNT_OWNER(HttpStatus.FORBIDDEN,"계좌 소유자와 유저 정보가 일치하지 않습니다."),
    REMAINING_ASSET(HttpStatus.BAD_REQUEST,"잔액이나 보유 주식이 남아 있는 계좌는 해지할 수 없습니다."),
    LAST_ACCOUNT(HttpStatus.BAD_REQUEST,"마지막 남은 계좌는 해지할 수 없습니다."),

    //stock
    STOCK_NOT_EXIST(HttpStatus.NOT_FOUND,"일치하는 종목이 없습니다."),
    INSUFFICIENT_STOCK(HttpStatus.BAD_REQUEST,"보유량이 부족합니다"),
    NO_STOCK_BALANCE(HttpStatus.BAD_REQUEST,"보유량이 없습니다"),
    INVALID_REQUEST_DATE(HttpStatus.BAD_REQUEST,"날짜가 유효하지 않습니다."),
    DUPLICATED_STOCK_CODE(HttpStatus.CONFLICT,"이미 등록된 종목코드입니다."),
    ORDER_NOT_EXIST(HttpStatus.NOT_FOUND,"주문 정보가 존재하지 않습니다."),
    ORDER_NOT_PENDING(HttpStatus.BAD_REQUEST,"체결되지 않은 주문만 취소할 수 있습니다."),

    //reconciliation
    // 장부가 틀렸다는 뜻이 아니라 검사를 끝내지 못했다는 뜻. 실패한 실행은 오류와 함께 기록에 남음
    RECONCILIATION_FAILED(HttpStatus.INTERNAL_SERVER_ERROR,"대사 검사를 마치지 못했습니다. 실행 기록에서 오류를 확인해 주세요."),
    RECONCILIATION_RUN_NOT_EXIST(HttpStatus.NOT_FOUND,"대사 실행 기록이 존재하지 않습니다."),
    ;

    private final HttpStatus status;
    private final String description;
}
