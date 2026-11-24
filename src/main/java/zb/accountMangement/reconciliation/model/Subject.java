package zb.accountMangement.reconciliation.model;

/**
 * 어긋난 기록. 계좌 자체나 전체 합처럼 따로 짚을 기록이 없으면 NONE이고 id는 null
 */
public record Subject(Kind kind, Long id) {

	public enum Kind {
		NONE, MEMBER, STOCK, ORDER, STOCK_TRANSFER, TRANSACTION, SYSTEM_ENTRY
	}
}
