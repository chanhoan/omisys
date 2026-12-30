-- order의 Outbox 폴러는 지금까지 켜진 적이 없다. 그대로 켜면 쌓인 PENDING 이벤트가 한꺼번에 발행되어
-- 오래된 알림이 고객에게 나가므로, 배포 직전에 폐기(FAILED) 처리한다. 폴러는 PENDING만 읽는다.
--
-- :LAST_STALE_ID 는 배포 직전에 아래 조회로 얻은 값으로 바꾼다. 시각 대신 id로 끊으므로 시간대에
-- 영향받지 않고, 배포 뒤 같은 값으로 다시 실행해도 새 이벤트는 건드리지 않는다. 다시 실행할 때 값을 새로 뽑지 않는다.
--   SELECT MAX(id), COUNT(*) FROM order_outbox_events WHERE status = 'PENDING';
-- PENDING이 없으면(NULL) 실행할 필요가 없다.
UPDATE order_outbox_events
SET status = 'FAILED', next_retry_at = NULL
WHERE status = 'PENDING'
  AND id <= :LAST_STALE_ID;
