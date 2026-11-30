-- 이체 수수료를 다시 계산할 수 있게 이체할 때의 시세를 두 줄에 남김.
-- 이미 있는 이체는 그때의 시세를 알 수 없어 지어내지 않고, 실제 시세가 될 수 없는 0으로 "모름"을 표시함.
-- NULL을 그대로 두면 CHECK가 NULL을 허용해야 해서 앞으로 시세를 빠뜨린 이체도 들어감
ALTER TABLE `trading` ADD COLUMN `market_price` bigint DEFAULT NULL;

UPDATE `trading` SET `market_price` = 0 WHERE `type` = 'TRANSFER';

ALTER TABLE `trading`
  ADD CONSTRAINT `chk_trading_market_price` CHECK (
    (`market_price` IS NOT NULL) = (`type` COLLATE utf8mb4_bin = 'TRANSFER') AND `market_price` >= 0);
