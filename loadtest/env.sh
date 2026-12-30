#!/usr/bin/env bash
# 측정 환경을 텍스트로 남긴다. 대상 서버의 /opt/omisys 에서 실행한다. 비밀값은 출력하지 않는다.
#   loadtest/env.sh > env.txt
set -uo pipefail

section() { printf '\n## %s\n' "$1"; }
sql() { docker exec -i omisys-mysql sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysql -uroot --table'; }

section "시각"
date -u +'UTC %F %T'; TZ=Asia/Seoul date +'KST %F %T'

section "서버"
TOKEN="$(curl -s -m 3 -X PUT http://169.254.169.254/latest/api/token -H 'X-aws-ec2-metadata-token-ttl-seconds: 60')"
for key in instance-type placement/availability-zone ami-id; do
  echo "$key $(curl -s -m 3 -H "X-aws-ec2-metadata-token: $TOKEN" "http://169.254.169.254/latest/meta-data/$key")"
done
lscpu | grep -E '^(Model name|CPU\(s\)|Thread|Core|L3)'
free -h; df -h /; lsblk -d -o NAME,SIZE,TYPE
. /etc/os-release; echo "OS $PRETTY_NAME / kernel $(uname -r) / docker $(docker version -f '{{.Server.Version}}')"

section "코드"
git log -1 --format='omisys %H %cI %s'

section "컨테이너: 이름 | 이미지 | digest | 메모리 제한 | JVM 옵션"
for name in $(docker ps --format '{{.Names}}' | sort); do
  image="$(docker inspect -f '{{.Image}}' "$name")"
  echo "$name | $(docker inspect -f '{{.Config.Image}}' "$name") | $(docker image inspect -f '{{join .RepoDigests ","}}' "$image" | sed 's/.*@//') | $(($(docker inspect -f '{{.HostConfig.Memory}}' "$name") / 1048576))MiB | $(docker inspect -f '{{range .Config.Env}}{{println .}}{{end}}' "$name" | sed -n 's/^JAVA_TOOL_OPTIONS=//p')"
done
docker exec order-service java -version 2>&1 | tail -3

section "측정에 영향을 주는 설정"
docker exec gateway-service printenv MAX_ACTIVE_USERS | sed 's/^/gateway MAX_ACTIVE_USERS=/'
docker exec payment-service printenv TOSS_BASE_URL | sed 's/^/payment TOSS_BASE_URL=/'
sql <<'SQL'
SHOW VARIABLES WHERE Variable_name IN ('version', 'max_connections', 'innodb_buffer_pool_size', 'innodb_flush_log_at_trx_commit', 'sync_binlog', 'log_bin', 'transaction_isolation');
SQL

section "데이터 규모 (추정 행 수) 와 인덱스"
sql <<'SQL'
ANALYZE TABLE omisys_order.p_order, omisys_payment.p_payment, omisys_user.p_user, omisys_product.p_product;
SELECT table_schema, table_name, table_rows FROM information_schema.tables WHERE table_schema LIKE 'omisys%' ORDER BY 1, 2;
SELECT table_schema, table_name, index_name, GROUP_CONCAT(column_name ORDER BY seq_in_index) AS cols
FROM information_schema.statistics WHERE table_schema LIKE 'omisys%' GROUP BY 1, 2, 3 ORDER BY 1, 2, 3;
SQL
