-- 결제 승인·취소가 payment_key, order_id로 결제를 찾는 조회용 인덱스. 이미 있으면 아무것도 하지 않는다.
-- 만드는 동안에도 읽기·쓰기는 된다(LOCK=NONE). 시작과 끝에는 테이블을 쓰는 열린 트랜잭션을 기다린다.
SET @ddl = IF(
  EXISTS (SELECT 1 FROM information_schema.statistics
          WHERE table_schema = DATABASE()
            AND table_name = 'p_payment'
            AND index_name = 'idx_p_payment_payment_key'),
  'DO 0',
  'ALTER TABLE p_payment ADD INDEX idx_p_payment_payment_key (payment_key), ALGORITHM=INPLACE, LOCK=NONE');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

SET @ddl = IF(
  EXISTS (SELECT 1 FROM information_schema.statistics
          WHERE table_schema = DATABASE()
            AND table_name = 'p_payment'
            AND index_name = 'idx_p_payment_order_id'),
  'DO 0',
  'ALTER TABLE p_payment ADD INDEX idx_p_payment_order_id (order_id), ALGORITHM=INPLACE, LOCK=NONE');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
