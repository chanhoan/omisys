#!/usr/bin/env bash
# 부하테스트용 DB 작업. 대상 서버의 /opt/omisys 에서 실행한다.
#   loadtest/db.sh bulk     과거 주문·결제 20만 건을 넣는다 (세트 1 전에 한 번만)
#   loadtest/db.sh verify   쿠폰·사전예약 초과 여부와 미처리 이벤트를 확인한다
set -euo pipefail

DATA="$(dirname "$0")/data.json"

sql() { docker exec -i omisys-mysql sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysql -uroot --default-character-set=utf8mb4 --table'; }
schema() { docker exec omisys-mysql printenv "$1_MYSQL_DATABASE"; }
field() { python3 -c 'import json,sys; print(json.load(open(sys.argv[1]))[sys.argv[2]])' "$DATA" "$1"; }

ORDER="$(schema ORDER)"
PAYMENT="$(schema PAYMENT)"
PROMOTION="$(schema PROMOTION)"
USERS="$(schema USER)"

bulk() {
  sql <<SQL
SET SESSION cte_max_recursion_depth = 200000;
SELECT MIN(user_id), COUNT(*) INTO @first, @users FROM $USERS.p_user WHERE username LIKE 'lt%';

INSERT INTO $ORDER.p_order (user_id, order_no, type, state, total_quantity, total_amount, shipping_amount,
  total_real_amount, point_price, coupon_price, address_alias, recipient, phone_number, zipcode,
  shipping_address, is_deleted, created_at, updated_at)
WITH RECURSIVE seq AS (SELECT 1 AS n UNION ALL SELECT n + 1 FROM seq WHERE n < 200000)
SELECT @first + n % @users, CONCAT('BULK-', n), 'STANDARD', 'DELIVERED', 1, 30000, 0, 30000, 0, 0,
  '집', '부하테스트', '010-0000-0000', '00000', '부하테스트 주소', 0,
  NOW() - INTERVAL n MINUTE, NOW() - INTERVAL n MINUTE
FROM seq;

INSERT INTO $ORDER.p_order_product (order_id, product_id, product_name, quantity, purchase_price)
SELECT order_id, UUID(), '과거 주문 상품', 1, 30000 FROM $ORDER.p_order WHERE order_no LIKE 'BULK-%';

INSERT INTO $PAYMENT.p_payment (order_id, toss_order_id, order_name, user_id, state, amount, payment_key, created_at)
SELECT order_id, order_no, order_no, user_id, 'PAYMENT', 30000, CONCAT('bulk_', order_id), created_at
FROM $ORDER.p_order WHERE order_no LIKE 'BULK-%';

SELECT COUNT(*) AS bulk_orders FROM $ORDER.p_order WHERE order_no LIKE 'BULK-%';
SQL
}

verify() {
  local coupon limited product
  coupon="$(field couponId)"
  limited="$(field limited)"
  product="$(field preOrderProductId)"
  sql <<SQL
SELECT '쿠폰 발급' AS item, COUNT(*) AS actual, $limited AS max_allowed, COUNT(*) - COUNT(DISTINCT user_id) AS duplicates
FROM $PROMOTION.p_user_coupon WHERE coupon_id = $coupon
UNION ALL
SELECT '사전예약 주문', COUNT(*), $limited, COUNT(*) - COUNT(DISTINCT o.user_id)
FROM $ORDER.p_order o JOIN $ORDER.p_order_product p ON p.order_id = o.order_id
WHERE o.type = 'PREORDER' AND p.product_id = '$product';

SELECT state, COUNT(*) AS orders FROM $ORDER.p_order WHERE order_no NOT LIKE 'BULK-%' GROUP BY state;
SELECT state, COUNT(*) AS payments FROM $PAYMENT.p_payment WHERE payment_key LIKE 'mock_%' GROUP BY state;
SELECT status, COUNT(*) AS order_outbox FROM $ORDER.order_outbox_events GROUP BY status;
SQL
}

case "${1:-}" in
  bulk | verify) "$1" ;;
  *) echo "사용법: $0 bulk|verify" >&2; exit 1 ;;
esac
