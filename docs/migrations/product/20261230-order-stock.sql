-- 주문번호별 재고 차감·복구 기록. 재고 변경과 같은 트랜잭션에서 저장해 중복 차감·복구를 막는다.
CREATE TABLE IF NOT EXISTS p_order_stock (
  order_no VARCHAR(50) NOT NULL,
  status   ENUM ('DEDUCTED', 'RESTORED') NOT NULL,
  PRIMARY KEY (order_no)
);
