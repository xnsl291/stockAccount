-- 대사 결과를 남겨 두는 테이블. 대사는 원장 테이블에 쓰지 않고 여기에만 씀.
-- 요청한 관리자를 member에 외래키로 묶지 않음. 대사 기록 때문에 회원 테이블의 변경이 막히지 않게 하려는 것임

-- 실패한 실행은 검사 수·불일치 수가 없고 오류만 있음. 실패를 "불일치 0건"으로 읽는 일이 없도록 DB가 두 상태를 갈라 둠
CREATE TABLE `reconciliation_run` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `requested_by` bigint NOT NULL,
  `started_at` datetime(6) NOT NULL,
  `finished_at` datetime(6) NOT NULL,
  `status` varchar(20) NOT NULL,
  `check_count` int DEFAULT NULL,
  `mismatch_count` bigint DEFAULT NULL,
  `error_message` varchar(1000) DEFAULT NULL,
  PRIMARY KEY (`id`),
  CONSTRAINT `chk_reconciliation_run_status` CHECK (
    (`status` COLLATE utf8mb4_bin = 'SUCCESS' AND `check_count` IS NOT NULL AND `mismatch_count` IS NOT NULL AND `error_message` IS NULL)
    OR (`status` COLLATE utf8mb4_bin = 'FAILED' AND `check_count` IS NULL AND `mismatch_count` IS NULL AND `error_message` IS NOT NULL))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- 검사마다 어긋난 것 전체 수. 불일치 줄은 검사마다 일부만 남기므로 전체 수는 여기서 봄
CREATE TABLE `reconciliation_check_result` (
  `run_id` bigint NOT NULL,
  `check_id` varchar(10) NOT NULL,
  `total` bigint NOT NULL,
  PRIMARY KEY (`run_id`, `check_id`),
  CONSTRAINT `fk_reconciliation_check_result_run` FOREIGN KEY (`run_id`) REFERENCES `reconciliation_run` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- 검사가 견주는 값은 모두 원 단위 금액이나 주식 수라 소수가 없음. 깨진 값끼리 곱하고 더해도 담기게 자릿수는 넉넉히 두고,
-- 비어 있는 칸을 견준 검사도 결과 저장에서 막히지 않게 NULL을 받음
CREATE TABLE `reconciliation_mismatch` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `run_id` bigint NOT NULL,
  `check_id` varchar(10) NOT NULL,
  `account_id` bigint DEFAULT NULL,
  `subject_kind` varchar(20) NOT NULL,
  `subject_id` bigint DEFAULT NULL,
  `field` varchar(50) NOT NULL,
  `expected` decimal(65, 0) DEFAULT NULL,
  `actual` decimal(65, 0) DEFAULT NULL,
  PRIMARY KEY (`id`),
  KEY `idx_reconciliation_mismatch_run` (`run_id`, `id`),
  CONSTRAINT `fk_reconciliation_mismatch_run` FOREIGN KEY (`run_id`) REFERENCES `reconciliation_run` (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
