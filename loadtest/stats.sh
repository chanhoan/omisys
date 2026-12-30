#!/bin/bash
# 컨테이너별 CPU·메모리와 호스트 상태를 약 5초 간격으로 남긴다
OUT="${OUT:-.}"
while :; do t=$(date -u +%FT%TZ); docker stats --no-stream --format "$t,{{.Name}},{{.CPUPerc}},{{.MemUsage}}" >> "$OUT"/docker-stats.csv; echo "$t,$(cut -d' ' -f1-3 /proc/loadavg),$(head -1 /proc/stat)" >> "$OUT"/host.csv; sleep 3; done
