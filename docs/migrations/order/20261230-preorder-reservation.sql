-- 처리한 사전예약 기록. 예약 하나가 주문 생성이나 슬롯 반환 중 하나로 한 번만 끝나게 한다.
CREATE TABLE IF NOT EXISTS p_preorder_reservation (
  reservation_id VARCHAR(36) NOT NULL,
  pre_order_id   BIGINT NOT NULL,
  user_id        BIGINT NOT NULL,
  order_id       BIGINT NULL,
  PRIMARY KEY (reservation_id),
  CONSTRAINT uk_preorder_reservation_order UNIQUE (order_id)
);
