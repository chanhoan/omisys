#!/usr/bin/env python3
"""demo_photos.json 의 사진을 .cache/demo/ 에 받아 검사한다. 사진 파일은 커밋하지 않는다.

    python3 scripts/seed/photos.py
"""

import hashlib
import json
import os
import sys
import time
import urllib.error
import urllib.request

import images

MANIFEST = os.path.join(os.path.dirname(os.path.abspath(__file__)), "demo_photos.json")
CACHE_DIR = os.path.join(images.CACHE_DIR, "demo")
USER_AGENT = "demo-photo-fetcher/1.0"
# Spring 의 multipart 기본 한도(파일당 1MB)보다 작아야 product 서비스가 받는다.
MAX_BYTES = 1_000_000
# 썸네일을 따로 만들지 않아 원본이 그대로 화면에 나간다. 너무 작으면 흐리게 보인다.
MIN_SIDE = 600
PAUSE_SECONDS = 1.5
ATTEMPTS = 5


class PhotoError(RuntimeError):
    pass


def jpeg_size(data):
    """JPEG 의 (너비, 높이). JPEG 이 아니면 None."""
    if data[:2] != b"\xff\xd8":
        return None
    i = 2
    while i + 9 < len(data) and data[i] == 0xFF:
        marker = data[i + 1]
        if 0xC0 <= marker <= 0xCF and marker not in (0xC4, 0xC8, 0xCC):
            return int.from_bytes(data[i + 7:i + 9], "big"), int.from_bytes(data[i + 5:i + 7], "big")
        i += 2 + int.from_bytes(data[i + 2:i + 4], "big")
    return None


def check(photo, data):
    def fail(reason):
        raise PhotoError("{}: {} ({})".format(photo["id"], reason, photo["image_url"]))

    if len(data) >= MAX_BYTES:
        fail("{}바이트, {}바이트 미만이어야 합니다".format(len(data), MAX_BYTES))
    size = jpeg_size(data)
    if not size:
        fail("JPEG 이 아닙니다")
    if min(size) < MIN_SIDE:
        fail("{}x{}, 짧은 변이 {} 이상이어야 합니다".format(size[0], size[1], MIN_SIDE))
    digest = hashlib.sha256(data).hexdigest()
    if digest != photo["sha256"]:
        fail("sha256 불일치. 기대 {!r}, 실제 {}".format(photo["sha256"], digest))


def _download(url):
    request = urllib.request.Request(url, headers={"User-Agent": USER_AGENT})
    for attempt in range(1, ATTEMPTS + 1):
        time.sleep(PAUSE_SECONDS)
        try:
            with urllib.request.urlopen(request, timeout=60) as response:
                return response.read(MAX_BYTES + 1)
        except urllib.error.HTTPError as e:
            if attempt == ATTEMPTS or (e.code != 429 and e.code < 500):
                raise PhotoError("내려받기 실패: HTTP {} {}".format(e.code, url))
            retry_after = e.headers.get("Retry-After", "")
            time.sleep(int(retry_after) if retry_after.isdigit() else 5 * attempt)
        except OSError as e:
            if attempt == ATTEMPTS:
                raise PhotoError("내려받기 실패: {} {}".format(e, url))


def fetch(photo):
    """검사를 통과한 캐시 파일 경로. 어긋나면 다른 사진으로 바꾸지 않고 PhotoError."""
    path = os.path.join(CACHE_DIR, photo["id"] + ".jpg")
    if os.path.exists(path):
        check(photo, images.read(path))
        return path
    data = _download(photo["image_url"])
    check(photo, data)
    os.makedirs(CACHE_DIR, exist_ok=True)
    with open(path + ".part", "wb") as f:
        f.write(data)
    os.replace(path + ".part", path)
    return path


def main():
    with open(MANIFEST, encoding="utf-8") as f:
        manifest = json.load(f)
    failed = 0
    for photo in manifest:
        try:
            print("[ok]", fetch(photo))
        except PhotoError as e:
            failed += 1
            print("[error]", e, file=sys.stderr)
    print("[info] 사진 {}장 중 실패 {}장".format(len(manifest), failed))
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
