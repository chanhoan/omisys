#!/bin/bash
# 사용법: BASE_URL=http://<앱 서버 사설 IP>:19091 ./run.sh <세트 번호>. 부하 서버의 ~/k6 에서 실행한다
cd ~/k6; ulimit -n 524288
vmstat -t 5 > results/set$1-k6host.txt & V=$!
for s in browse order coupon preorder; do
  echo "START $s $(date -u +%FT%TZ)" | tee -a results/set$1-times.txt
  ./k6 run -q -e SET=$1 -e SCENARIO=$s -e BASE_URL="${BASE_URL:?앱 서버 주소가 필요하다}" load.js 2> results/set$1-$s.err
  echo "END $s $(date -u +%FT%TZ)" | tee -a results/set$1-times.txt
  sleep 30
done
kill $V; echo ALLDONE
