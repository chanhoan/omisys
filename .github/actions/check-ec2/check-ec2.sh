#!/bin/bash
# 꺼진 인스턴스는 패킷에 응답하지 않아 시간 초과가 난다. 이때만 배포를 건너뛴다.
# 연결 거부나 이름 해석 실패는 서버나 설정의 문제이므로 실패로 남긴다.
set -u

if [ -z "${EC2_HOST:-}" ]; then
  echo "::error::EC2_HOST 가 비어 있습니다."
  exit 1
fi

for attempt in 1 2 3; do
  timeout 10 bash -c 'exec 3<>"/dev/tcp/$EC2_HOST/22"' 2>/dev/null
  status=$?
  if [ "$status" -eq 0 ]; then
    echo "running=true" >> "$GITHUB_OUTPUT"
    exit 0
  fi
  if [ "$status" -ne 124 ]; then
    echo "::error::EC2 22번 포트 연결이 시간 초과가 아닌 이유로 실패했습니다."
    exit 1
  fi
  echo "attempt $attempt: timeout"
done

echo "::warning::EC2 가 응답하지 않아 배포를 건너뜁니다. 서버를 켠 뒤 저장소를 갱신하고 start.sh 를 실행하세요."
echo "running=false" >> "$GITHUB_OUTPUT"
