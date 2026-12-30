-- 회원의 주문을 찾는 조회(내 주문 목록, 사전예약 주문 확인)용 인덱스. 이미 있으면 아무것도 하지 않는다.
-- 만드는 동안에도 읽기·쓰기는 된다(LOCK=NONE). 시작과 끝에는 테이블을 쓰는 열린 트랜잭션을 기다린다.
SET @ddl = IF(
  EXISTS (SELECT 1 FROM information_schema.statistics
          WHERE table_schema = DATABASE()
            AND table_name = 'p_order'
            AND index_name = 'idx_p_order_user_id'),
  'DO 0',
  'ALTER TABLE p_order ADD INDEX idx_p_order_user_id (user_id), ALGORITHM=INPLACE, LOCK=NONE');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
