#!/usr/bin/env python3
"""시연용 패션 상품, 사전예약, 이벤트와 쿠폰, 리뷰를 HTTP API 로 채운다.

데이터는 demo_catalog.json 과 demo_photos.json 만 고치면 늘어난다. 이미 있는 것은
이름으로 알아보고 건너뛰므로 중간에 끊겨도 다시 실행하면 이어진다. 지우는 것은 없다.

compose 네트워크 안에서 서비스에 직접 붙는다. 리뷰는 실제로 주문하고 결제까지 하므로
payment 가 가짜 Toss 를 쓰는 서버(LOADTEST=1 ./start.sh)에서만 만든다.

    docker run --rm -e DEMO_PASSWORD \\
        -e PAYMENT_TOSS_BASE_URL="$(docker exec payment-service printenv TOSS_BASE_URL)" \\
        --network omisys-network -v /opt/omisys:/repo python:3.12-alpine \\
        python /repo/scripts/seed/demo.py

    python3 scripts/seed/demo.py --dry-run      # 데이터 검사만, 아무것도 보내지 않는다
"""

import argparse
import base64
import json
import os
import re
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
from datetime import datetime, timedelta, timezone

import api
import catalog
import images
import photos

HERE = os.path.dirname(os.path.abspath(__file__))
CATALOG = os.path.join(HERE, "demo_catalog.json")
SERVICE_URL = "http://{}-service:8080"
TOSS_URL = "http://toss-mock:8080"
KST = timezone(timedelta(hours=9))  # 서버는 시간대 없는 LocalDateTime 을 KST 로 본다
DEMO_DAYS = 30
WAIT_SECONDS = 60
USER_ROLE = "ROLE_USER"

FASHION_TREE = {top: subs for top, subs in catalog.CATEGORY_TREE if top in ("패션의류", "패션잡화")}
CLOTHES_SIZES = catalog.SIZE_SETS["패션의류"] + ["FREE"]
SHOE_CATEGORIES = ("운동화", "구두")
SHOE_SIZES = [str(mm) for mm in range(220, 295, 5)]
# DB 컬럼이 VARCHAR(255) 라 DTO 에 제한이 없어도 더 길면 저장에 실패한다.
COLUMN_LENGTH = 255


class NotFakeToss(RuntimeError):
    pass


# ---------------------------------------------------------------- 검사

def sizes_for(category):
    if category in SHOE_CATEGORIES:
        return SHOE_SIZES
    return CLOTHES_SIZES if category in FASHION_TREE["패션의류"] else ["FREE"]


def validate(data, manifest):
    """문제 목록을 돌려준다. 비어 있으면 통과."""
    errors = []

    def need(ok, message):
        if not ok:
            errors.append(message)

    def text(value, limit=COLUMN_LENGTH):
        return isinstance(value, str) and 0 < len(value.strip()) and len(value) <= limit

    def unique(values, what):
        for value in sorted({v for v in values if values.count(v) > 1}):
            errors.append("{} 중복: {}".format(what, value))

    photo_ids = [p.get("id") for p in manifest]
    unique(photo_ids, "사진 id")
    for photo in manifest:
        label = "사진 {}".format(photo.get("id"))
        for key in ("id", "page_url", "image_url", "creator", "license", "license_url", "sha256"):
            need(text(photo.get(key), 2000), "{}: {} 가 비었습니다".format(label, key))
        need(str(photo.get("license", "")).startswith(("CC0", "Public domain")), label + ": CC0/Public domain 만 됩니다")
        need(str(photo.get("image_url", "")).startswith("https://"), label + ": https 주소여야 합니다")
        need(re.fullmatch(r"[0-9a-f]{64}", str(photo.get("sha256", ""))), label + ": sha256 형식")
        need(re.fullmatch(r"[a-z0-9-]+", str(photo.get("id", ""))), label + ": id 는 영소문자, 숫자, -")

    users = [u["username"] for u in data["users"]]
    unique(users, "사용자")
    for user in data["users"]:
        need(re.fullmatch(r"[a-z0-9]{4,10}", user["username"]) and text(user["nickname"]), "사용자 형식: " + user["username"])

    products = {p["name"]: p for p in data["products"]}
    unique([p["name"] for p in data["products"]], "상품 이름")
    leaves = [sub for subs in FASHION_TREE.values() for sub in subs]
    for p in data["products"]:
        name = p["name"]
        for key in ("name", "brand", "color", "description"):
            need(text(p[key]), "{}: {} 는 1~255자".format(name, key))
        need(p["photo"] in photo_ids and p.get("detailPhoto", p["photo"]) in photo_ids, name + ": 없는 사진 id")
        need(p["category"] in leaves, "{}: 없는 카테고리 {}".format(name, p["category"]))
        if p["category"] in leaves:
            need(p["size"] in sizes_for(p["category"]), "{}: {} 에 맞지 않는 사이즈 {}".format(name, p["category"], p["size"]))
        price, discount = p["price"], p["discountPercent"]
        need(type(price) is int and price >= 1000 and price % 1000 in (0, 900), name + ": 가격은 1000원 이상, 000 또는 900 으로 끝")
        need(type(discount) is int and 0 <= discount < 100, name + ": 할인율은 0~99 정수")
        if type(price) is int and type(discount) is int:
            need(price * (100 - discount) % 1000 == 0, name + ": 할인가가 10원 단위가 아닙니다")
        need(type(p["stock"]) is int and p["stock"] >= 0, name + ": 재고")
        need(type(p["limitCountPerUser"]) is int and p["limitCountPerUser"] >= 0, name + ": 구매 한도")
        need(p["tags"] and all(text(t) for t in p["tags"]) and p["tags"][0] != "COUPON",
             name + ": 첫 태그는 배지로 보이므로 COUPON 이 아닌 태그여야 합니다")
        if "NEW" in p["tags"]:
            need(discount == 0 and p["stock"] > 0, name + ": 할인이나 품절이면 NEW 배지가 가려집니다")

        reviews = p.get("reviews", [])
        unique([r["user"] for r in reviews], name + " 리뷰 작성자")
        need(not reviews or p["stock"] >= len(reviews), name + ": 리뷰용 주문을 할 재고가 부족합니다")
        for r in reviews:
            need(r["user"] in users, "{}: 없는 리뷰 작성자 {}".format(name, r["user"]))
            need(r["rating"] in (1, 2, 3, 4, 5) and text(r["content"], 1000), name + ": 리뷰 별점 1~5, 내용 1~1000자")

    values = list(products.values())
    need(any(p["stock"] == 0 for p in values), "품절 상품(stock 0)이 하나는 있어야 합니다")
    need(any(p["discountPercent"] for p in values), "할인 상품이 하나는 있어야 합니다")
    need(any("NEW" in p["tags"] for p in values), "신상품(NEW 태그)이 하나는 있어야 합니다")

    unique([x["title"] for x in data["preorders"]], "사전예약 제목")
    for x in data["preorders"]:
        need(text(x["title"]), "사전예약 제목: " + x["title"])
        # 서버는 재고가 예약 수량보다 커야 받는다.
        need(x["product"] in products and 0 < x["quantity"] < products[x["product"]]["stock"],
             x["title"] + ": 있는 상품이어야 하고 수량은 재고보다 작아야 합니다")

    unique([e["title"] for e in data["events"]], "이벤트 제목")
    unique([e["coupon"]["name"] for e in data["events"]], "쿠폰 이름")
    for e in data["events"]:
        need(text(e["title"], 100) and text(e["content"]), "이벤트 제목 100자, 내용 255자: " + e["title"])
        need(e["product"] in products, e["title"] + ": 없는 상품")
        c = e["coupon"]
        need(text(c["name"], 100) and c["discountType"] in ("PRICE", "PERCENTAGE")
             and c["discountValue"] > 0 and c["quantity"] >= len(users), e["title"] + ": 쿠폰 값")
    return errors


# ---------------------------------------------------------------- HTTP

class _NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *args):
        return None


_OPENER = urllib.request.build_opener(_NoRedirect)


def call(service, method, path, body=None, claims=None):
    """(data, headers). 302 는 따라가지 않고 그대로 돌려준다."""
    url = SERVICE_URL.format(service) + path
    headers = {"Content-Type": "application/json"}
    if claims:
        headers[api.X_USER_CLAIMS] = urllib.parse.quote(json.dumps(claims))
    request = urllib.request.Request(
        url, method=method, headers=headers,
        data=None if body is None else json.dumps(body, ensure_ascii=False).encode())
    try:
        with _OPENER.open(request, timeout=60) as response:
            raw = response.read()
            return (json.loads(raw).get("data") if raw else None), response.headers
    except urllib.error.HTTPError as e:
        if e.code == 302:
            return None, e.headers
        raise api.ApiError(e.code, e.read().decode("utf-8", "replace"), url)


def rows(service, path, claims=None):
    """Spring Page 를 끝까지 읽는다."""
    page = 0
    while True:
        separator = "&" if "?" in path else "?"
        data = call(service, "GET", "{}{}page={}&size=100".format(path, separator, page), claims=claims)[0]
        yield from data["content"]
        page += 1
        if page >= data["totalPages"]:
            return


def wait(read, what):
    """Kafka 를 거치는 상태는 몇 초 늦게 바뀐다."""
    deadline = time.time() + WAIT_SECONDS
    while True:
        value = read()
        if value:
            return value
        if time.time() > deadline:
            raise RuntimeError("{} 을(를) {}초 동안 기다렸지만 바뀌지 않았습니다".format(what, WAIT_SECONDS))
        time.sleep(1)


def check_fake_toss():
    """주문을 만들기 전에 확인한다. 둘 중 하나라도 아니면 주문하지 않는다."""
    hint = "가짜 Toss 가 아니면 리뷰용 주문을 만들지 않습니다. "
    # payment 컨테이너의 설정. 이 컨테이너 안에서는 읽을 수 없어 docker exec 값을 받는다.
    configured = os.environ.get("PAYMENT_TOSS_BASE_URL", "")
    if configured != TOSS_URL:
        raise NotFakeToss(hint + "PAYMENT_TOSS_BASE_URL={!r}, 필요한 값 {!r}".format(configured, TOSS_URL))
    # mock 컨테이너만 남고 payment 는 되돌아간 경우가 있으므로 위 값과 함께 본다.
    try:
        with urllib.request.urlopen(TOSS_URL + "/v1/payments/demo-probe", timeout=10):
            pass
    except urllib.error.HTTPError as e:
        if e.code == 404 and b"NOT_FOUND_PAYMENT" in e.read():
            return
    except OSError:
        pass
    raise NotFakeToss(hint + TOSS_URL + " 이 가짜 Toss 처럼 응답하지 않습니다")


# ---------------------------------------------------------------- 시딩

class Seeder:
    def __init__(self, data, manifest, password):
        self.data = data
        self.manifest = {p["id"]: p for p in manifest}
        self.password = password
        self.client = api.ProductApi(SERVICE_URL.format("product"))
        self.products = {}  # 이름 -> ProductResponse
        self.users = {}  # username -> {"claims", "addressId"}
        self.coupon_ids = []
        self.counts = {"생성": 0, "건너뜀": 0, "실패": 0}

    def note(self, result, what):
        self.counts[result] += 1
        print("[{}] {}".format(result, what), flush=True)

    def step(self, what, action):
        """action 은 새로 만들었으면 True, 이미 있으면 False. 실패해도 다음 항목으로 간다."""
        try:
            self.note("생성" if action() else "건너뜀", what)
        except NotFakeToss:
            raise
        except Exception as e:
            self.note("실패", "{}: {!r}".format(what, e))

    def run(self):
        paths = {}
        used = {p[key] for p in self.data["products"] for key in ("photo", "detailPhoto") if key in p}
        for photo_id in sorted(used):
            paths[photo_id] = photos.fetch(self.manifest[photo_id])  # 하나라도 어긋나면 아무것도 만들지 않는다
        category_ids = self.ensure_categories()
        self.load_products(category_ids.values())

        # 신상품순이 보이는 순서이므로 NEW 를 마지막에 만든다.
        for p in sorted(self.data["products"], key=lambda p: "NEW" in p["tags"]):
            self.step("상품 " + p["name"], lambda: self.create_product(p, category_ids, paths))
        self.load_products(category_ids.values())
        # 상품 등록의 검색 색인이 비동기라 등록이 모두 끝난 뒤에 품절을 건다.
        for p in self.data["products"]:
            if p["stock"] == 0:
                self.step("품절 처리 " + p["name"], lambda: self.mark_soldout(p["name"]))

        for x in self.data["preorders"]:
            self.step("사전예약 " + x["title"], lambda: self.ensure_preorder(x))
        for e in self.data["events"]:
            self.step("이벤트 " + e["title"], lambda: self.ensure_event(e))
            self.step("쿠폰 " + e["coupon"]["name"], lambda: self.ensure_coupon(e))

        for user in self.data["users"]:
            self.step("사용자 " + user["username"], lambda: self.ensure_user(user))
        for username in self.users:
            self.step("쿠폰 발급 요청 " + username, lambda: self.claim_coupons(username))
        self.seed_reviews()

    def ensure_categories(self):
        existing = {}
        for top in self.client.list_categories():
            existing[top["name"]] = top["categoryId"]
            for sub in top.get("subCategories") or []:
                existing[sub["name"]] = sub["categoryId"]
        needed = {p["category"] for p in self.data["products"]}
        for top, subs in FASHION_TREE.items():
            for sub in subs:
                if sub in needed and sub not in existing:
                    if top not in existing:
                        existing[top] = self.client.create_category(top)
                        self.note("생성", "카테고리 " + top)
                    existing[sub] = self.client.create_category(sub, existing[top])
                    self.note("생성", "카테고리 " + sub)
        # 상품 중복을 놓치지 않게 데이터에 없는 패션 카테고리도 함께 훑는다.
        return {sub: existing[sub] for subs in FASHION_TREE.values() for sub in subs if sub in existing}

    def load_products(self, category_ids):
        # 검색 색인은 늦게 반영되므로 DB 를 읽는 관리자 목록을 쓴다.
        for category_id in category_ids:
            for p in rows("product", "/api/products?categoryId={}".format(category_id), api.ADMIN_CLAIMS):
                self.products[p["productName"]] = p

    def create_product(self, p, category_ids, paths):
        if p["name"] in self.products:
            return False
        self.client.create_product(
            {
                "categoryId": category_ids[p["category"]], "productName": p["name"], "brandName": p["brand"],
                "mainColor": p["color"], "size": p["size"], "originalPrice": p["price"],
                "discountPercent": p["discountPercent"], "stock": p["stock"], "description": p["description"],
                "limitCountPerUser": p["limitCountPerUser"], "tags": p["tags"],
            },
            images.read(paths[p["photo"]]),
            images.read(paths[p.get("detailPhoto", p["photo"])]),
        )
        return True

    def mark_soldout(self, name):
        product = self.products[name]
        if product["soldout"]:
            return False
        call("product", "PATCH", "/api/products/{}?soldout=true".format(product["productId"]), claims=api.ADMIN_CLAIMS)
        return True

    def ensure_preorder(self, x):
        def find():
            return next((o for o in rows("product", "/api/preorders/search", api.ADMIN_CLAIMS) if o["preOrderTitle"] == x["title"]), None)

        now = datetime.now(KST).replace(tzinfo=None, microsecond=0)
        found, created = find(), False
        if not found:
            end = now + timedelta(days=DEMO_DAYS)
            call("product", "POST", "/api/preorders", {
                "productId": self.products[x["product"]]["productId"], "preOrderTitle": x["title"],
                "availableQuantity": x["quantity"], "startDateTime": (now - timedelta(hours=1)).isoformat(),
                "endDateTime": end.isoformat(), "releaseDateTime": (end + timedelta(days=14)).isoformat(),
            }, api.ADMIN_CLAIMS)
            found, created = find(), True
        elif found["endDateTime"] <= now.isoformat():
            print("[주의] 사전예약 기간이 끝났습니다: " + x["title"])
        if found["state"] == "INITIALIZED":
            call("product", "PATCH", "/api/preorders/{}/open".format(found["preOrderId"]), claims=api.ADMIN_CLAIMS)
        return created

    def find_event(self, title):
        return next((e for e in rows("promotion", "/api/events", api.ADMIN_CLAIMS) if e["title"] == title), None)

    def ensure_event(self, e):
        now = datetime.now(KST).replace(tzinfo=None, microsecond=0)
        found = self.find_event(e["title"])
        if found:
            if found["endAt"] <= now.isoformat():
                print("[주의] 이벤트 기간이 끝났습니다: " + e["title"])
            return False
        call("promotion", "POST", "/api/events", {
            "title": e["title"], "content": e["content"], "imgUrl": self.products[e["product"]]["originImgUrl"],
            "startAt": (now - timedelta(hours=1)).isoformat(),
            "endAt": (now + timedelta(days=DEMO_DAYS)).isoformat(),
        }, api.ADMIN_CLAIMS)
        return True

    def ensure_coupon(self, e):
        event = self.find_event(e["title"])
        if not event:
            raise RuntimeError("이벤트가 없습니다")
        coupon = e["coupon"]

        def find():
            return next((c for c in rows("promotion", "/api/coupons?sort=id,desc", api.ADMIN_CLAIMS)
                         if c["name"] == coupon["name"] and c["eventId"] == event["id"]), None)

        found, created = find(), False
        if not found:
            now = datetime.now(KST)
            call("promotion", "POST", "/api/coupons/event", {
                **coupon, "type": "EVENT", "eventId": event["id"],
                "startDate": (now - timedelta(hours=1)).isoformat(timespec="milliseconds"),
                "endDate": (now + timedelta(days=DEMO_DAYS)).isoformat(timespec="milliseconds"),
            }, api.ADMIN_CLAIMS)
            found, created = find(), True
        self.coupon_ids.append(found["couponId"])
        return created

    def ensure_user(self, user):
        username, created = user["username"], False
        credentials = {"username": username, "password": self.password}
        try:
            headers = call("auth", "POST", "/api/auth/sign-in", credentials)[1]
        except api.ApiError:
            # 비밀번호가 다른 기존 계정이면 가입이 409 로 실패한다. DEMO_PASSWORD 를 확인한다.
            call("user", "POST", "/api/users/sign-up", {
                **credentials, "nickname": user["nickname"], "email": username + "@demo.invalid"})
            headers, created = call("auth", "POST", "/api/auth/sign-in", credentials)[1], True

        token = next(c.split(";")[0].split("=", 1)[1]
                     for c in headers.get_all("Set-Cookie") if c.startswith("accessToken="))
        payload = token.split(".")[1]
        raw = json.loads(base64.urlsafe_b64decode(payload + "=" * (-len(payload) % 4)))
        claims = {"userId": raw["USER_ID"], "username": raw["USER_NAME"], "role": raw["USER_ROLE"]}
        if claims["role"] != USER_ROLE:
            raise RuntimeError("일반 사용자 계정이 아닙니다")

        addresses = call("user", "GET", "/api/address/me", claims=claims)[0]
        if not addresses:
            call("user", "POST", "/api/address", {
                "alias": "집", "recipient": user["nickname"], "phoneNumber": "010-0000-0000",
                "zipcode": "00000", "address": "시연용 주소 (배송되지 않음)", "isDefault": True,
            }, claims)
            addresses = call("user", "GET", "/api/address/me", claims=claims)[0]
        self.users[username] = {"claims": claims, "addressId": addresses[0]["id"]}
        return created

    def claim_coupons(self, username):
        # 화면에 쿠폰 받기 버튼이 없어, 시연 계정에는 여기서 발급해 둔다.
        claims = self.users[username]["claims"]
        owned = {c["couponId"] for c in rows("promotion", "/api/coupons/me", claims)}
        missing = [c for c in self.coupon_ids if c not in owned]
        for coupon_id in missing:
            call("promotion", "POST", "/api/coupons/event/{}".format(coupon_id), claims=claims)
        return bool(missing)

    def reviewed(self, product_id, claims):
        found = rows("review", "/api/reviews?productId=" + product_id, claims)
        return any(r["userId"] == claims["userId"] for r in found)

    def seed_reviews(self):
        pending = []
        for p in self.data["products"]:
            for review in p.get("reviews", []):
                what = "리뷰 {} / {}".format(review["user"], p["name"])
                try:
                    product_id = self.products[p["name"]]["productId"]
                    user = self.users[review["user"]]
                    if self.reviewed(product_id, user["claims"]):
                        self.note("건너뜀", what)
                    else:
                        pending.append((what, product_id, user, review))
                except Exception as e:
                    self.note("실패", "{}: {!r}".format(what, e))
        if not pending:
            return
        try:
            check_fake_toss()
            for what, product_id, user, review in pending:
                self.step(what, lambda: self.buy_and_review(product_id, user, review))
        except NotFakeToss as e:
            self.note("실패", "리뷰 {}건: {}".format(len(pending), e))

    def buy_and_review(self, product_id, user, review):
        claims = user["claims"]

        def find_order():
            """지난 실행이 남긴 주문이 있으면 이어서 진행한다."""
            return next((o for o in rows("order", "/api/orders/me", claims)
                         if o["orderType"] != "사전예약" and o["orderState"] != "주문 취소"
                         and any(i["productId"] == product_id for i in o["myOrderProducts"])), None)

        def state():
            return call("order", "GET", "/api/orders/{}".format(order_id), claims=claims)[0]["orderState"]

        def pay(checkout_url):
            if not checkout_url.startswith("http://toss-mock/"):
                raise NotFakeToss("결제 주소가 가짜 Toss 가 아닙니다. 결제하지 않고 멈춥니다: " + checkout_url.split("?")[0])
            key = urllib.parse.parse_qs(urllib.parse.urlsplit(checkout_url).query)["paymentKey"][0]
            location = call("payment", "GET", "/payments/success?paymentKey=" + key)[1].get("Location", "")
            if "status=success" not in location:
                raise RuntimeError("결제 승인 실패: " + location)

        order = find_order()
        if order:
            order_id = order["orderId"]
            if order["orderState"] == "결제 대기중":
                pay(call("order", "POST", "/api/orders/{}/checkout".format(order_id), claims=claims)[0]["checkoutUrl"])
        else:
            item = {"productId": product_id, "quantity": 1}
            call("order", "POST", "/api/carts/products", item, claims)
            call("order", "PATCH", "/api/carts/products", item, claims)  # 담기는 누적이라 수량을 1 로 맞춘다
            created = call("order", "POST", "/api/orders", {
                "orderType": "STANDARD", "pointPrice": 0, "addressId": user["addressId"],
                "orderProductInfos": [item]}, claims)[0]
            order_id = created["orderId"]
            pay(created["checkoutUrl"])
        wait(lambda: state() != "결제 대기중", "결제 반영")

        if state() not in ("배송 완료", "구매 확정"):
            path = "/api/deliveries/all?userId={}".format(claims["userId"])
            delivery = wait(lambda: next((d for d in rows("delivery", path, api.ADMIN_CLAIMS)
                                          if d["orderId"] == order_id), None), "배송 생성")
            base = "/api/deliveries/{}".format(delivery["deliveryId"])
            if delivery["state"] == "READY_FOR_SHIPMENT":
                call("delivery", "PATCH", base + "/invoice?courier=CJ_LOGISTICS&invoiceNumber=1234567890",
                     claims=api.ADMIN_CLAIMS)
                wait(lambda: state() in ("배송중", "배송 완료"), "배송중")
            if delivery["state"] != "DELIVERED":
                call("delivery", "PATCH", base + "/state/DELIVERED", claims=api.ADMIN_CLAIMS)
            wait(lambda: state() == "배송 완료", "배송 완료")
        if state() != "구매 확정":
            call("order", "PATCH", "/api/orders/{}/purchase-confirm".format(order_id), claims=claims)
        call("review", "POST", "/api/reviews", {
            "productId": product_id, "orderId": order_id,
            "rating": review["rating"], "content": review["content"]}, claims)
        return True


def main(argv):
    parser = argparse.ArgumentParser(description="시연용 데이터 시더")
    parser.add_argument("--dry-run", action="store_true", help="데이터 검사만 한다")
    args = parser.parse_args(argv)

    with open(CATALOG, encoding="utf-8") as f:
        data = json.load(f)
    with open(photos.MANIFEST, encoding="utf-8") as f:
        manifest = json.load(f)
    errors = validate(data, manifest)
    for error in errors:
        print("[error] " + error, file=sys.stderr)
    if errors:
        return 1
    print("[info] 상품 {}, 사진 {}, 사전예약 {}, 이벤트/쿠폰 {}, 리뷰 {}".format(
        len(data["products"]), len(manifest), len(data["preorders"]), len(data["events"]),
        sum(len(p.get("reviews", [])) for p in data["products"])))
    if args.dry_run:
        for p in data["products"]:
            print("  {category} | {name} | {size} | {price:,}원 {discountPercent}% | 재고 {stock}".format(**p))
        return 0

    password = os.environ.get("DEMO_PASSWORD", "")
    if not re.fullmatch(r"[a-zA-Z0-9_#$%^!-]{8,15}", password):
        print("[error] DEMO_PASSWORD 환경변수가 필요합니다 (8~15자, 영문/숫자/_#$%^!-)", file=sys.stderr)
        return 1

    seeder = Seeder(data, manifest, password)
    try:
        seeder.run()
    except Exception as e:
        seeder.note("실패", "중단: {!r}".format(e))
    print("[info] " + ", ".join("{} {}".format(k, v) for k, v in seeder.counts.items()))
    return 1 if seeder.counts["실패"] else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
