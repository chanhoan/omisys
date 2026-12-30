-- 주문당 배송 한 건을 보장한다. 이미 제약이 있으면 아무것도 하지 않는다.
-- 먼저 중복을 확인한다. 결과가 있으면 ALTER가 실패하므로, 실제 배송 건만 남기고 정리한 뒤 다시 실행한다.
SELECT order_id, COUNT(*) AS deliveries, GROUP_CONCAT(delivery_id, ':', state) AS details
FROM p_delivery
GROUP BY order_id
HAVING COUNT(*) > 1;

SET @ddl = IF(
  EXISTS (SELECT 1 FROM information_schema.statistics
          WHERE table_schema = DATABASE()
            AND table_name = 'p_delivery'
            AND index_name = 'UK_DELIVERY_ORDER_ID'),
  'DO 0',
  'ALTER TABLE p_delivery ADD CONSTRAINT UK_DELIVERY_ORDER_ID UNIQUE (order_id)');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;
