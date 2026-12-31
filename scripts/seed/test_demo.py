"""demo.py 를 메모리 안의 가짜 서버에 대고 돌려 본다. 요청 모양은 실제 Java DTO 를 읽어 비교한다.

    python3 -m unittest discover -s scripts/seed
"""

import base64
import contextlib
import copy
import hashlib
import io
import json
import os
import pathlib
import re
import tempfile
import threading
import unittest
import urllib.parse
from email.parser import BytesParser
from email.policy import default
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

import demo
import photos

SERVICES = pathlib.Path(__file__).resolve().parents[2] / "service"
PASSWORD = "Unit-test1!"


def sample(data):
    """흐름 테스트용 작은 묶음. 카탈로그가 커져도 테스트 시간이 늘지 않게 한다."""
    products = {p["name"]: p for p in data["products"]}
    pick = [x["product"] for x in data["preorders"] + data["events"]]
    pick += [p["name"] for p in data["products"] if len(p.get("reviews", [])) >= 2][:3]
    pick += [next(p["name"] for p in data["products"] if p["stock"] == 0),
             next(p["name"] for p in data["products"] if "NEW" in p["tags"])]
    chosen = [dict(products[n], reviews=products[n].get("reviews", [])[:2]) for n in dict.fromkeys(pick)]
    reviewers = {r["user"] for p in chosen for r in p["reviews"]}
    users = [u for u in data["users"] if u["username"] in reviewers]
    return dict(data, products=chosen, users=users)


def dto(path, name):
    """{필드: (필수 여부, 정규식, 최대 길이)}. path 는 service/ 아래 Java 파일."""
    source = next(SERVICES.glob(path)).read_text(encoding="utf-8")
    start = re.search(r"class {}\b[^{{]*{{".format(name), source).end()
    fields, annotations = {}, []
    for line in source[start:].splitlines():
        line = line.strip()
        field = re.match(r"private [\w<>, ]+ (\w+)\s*(=[^;]*)?;", line)
        if line.startswith("@"):
            annotations.append(line)
        elif field:
            text = " ".join(annotations)
            regexp = re.search(r'regexp = "((?:\\.|[^"])*)"', text)
            limit = re.search(r"@Size\(max = (\d+)", text)
            fields[field[1]] = (bool(re.search(r"@(NotNull|NotBlank|NotEmpty)", text)),
                                regexp and regexp[1].replace("\\\\", "\\"), limit and int(limit[1]))
            annotations = []
        elif re.match(r"(public )?(static )?class ", line):
            break
    assert fields, path
    return fields


def jpeg(width=800, height=800, tail=b""):
    return (b"\xff\xd8\xff\xc0\x00\x11\x08" + height.to_bytes(2, "big") + width.to_bytes(2, "big")
            + b"\x03" + b"\x00" * 9 + b"\xff\xd9" + tail)


class Fake:
    """compose 서비스들과 toss-mock 이 하는 일 중 시더가 보는 만큼만."""

    def __init__(self):
        self.categories, self.products, self.preorders, self.events, self.coupons = [], [], [], [], []
        self.users, self.carts, self.orders, self.deliveries, self.reviews = {}, {}, [], [], []
        self.issued = set()
        self.log = []
        self.faults = {}  # (메서드, 경로 정규식) -> [건너뛸 횟수, "before"|"after"]
        self.photos = {}
        self.throttle = 0
        self.checkout_host = "toss-mock"
        self.ids = 0

    def next_id(self):
        self.ids += 1
        return self.ids


class Handler(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def send(self, status, data=None, headers=(), raw=None):
        body = raw if raw is not None else json.dumps({"data": data}).encode()
        self.send_response(status)
        for key, value in headers:
            self.send_header(key, value)
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def handle_any(self):
        fake = self.server.fake
        url = urllib.parse.urlsplit(self.path)
        query = dict(urllib.parse.parse_qsl(url.query))
        raw = self.rfile.read(int(self.headers.get("Content-Length") or 0))
        service, _, path = url.path[1:].partition("/")
        path = "/" + path
        fake.log.append((self.command, service, path))
        for (method, pattern), fault in list(fake.faults.items()):
            if method == self.command and re.fullmatch(pattern, path):
                if fault[0]:
                    fault[0] -= 1
                    break
                del fake.faults[method, pattern]
                if fault[1] == "after":  # 서버는 처리했는데 응답이 유실된 경우
                    self.route(fake, service, path, query, raw, lambda *a, **k: None)
                return self.send(500, "fault")
        try:
            self.route(fake, service, path, query, raw, self.send)
        except AssertionError as e:
            self.server.violations.append("{} {}: {}".format(self.command, path, e))
            self.send(400, str(e))

    do_GET = do_POST = do_PATCH = handle_any

    def claims(self, admin=False):
        header = self.headers.get("X-User-Claims")
        assert header, "X-User-Claims 없음"
        claims = json.loads(urllib.parse.unquote(header))
        assert claims["role"] == ("ROLE_ADMIN" if admin else "ROLE_USER"), "role " + claims["role"]
        return claims

    def body(self, raw, path, name):
        payload = json.loads(raw)
        self.shape(payload, dto(path, name))
        return payload

    def shape(self, payload, fields):
        assert set(payload) <= set(fields), "DTO 에 없는 필드 {}".format(set(payload) - set(fields))
        for key, (required, regexp, limit) in fields.items():
            value = payload.get(key)
            assert not required or value not in (None, "", []), key + " 필수"
            assert not regexp or value is None or re.fullmatch(regexp, value), key + " 형식"
            assert not limit or value is None or len(value) <= limit, key + " 길이"

    def route(self, fake, service, path, query, raw, send):
        method = self.command

        def page(items):
            size, number = int(query.get("size", 20)), int(query.get("page", 0))
            send(200, {"content": items[number * size:(number + 1) * size], "totalPages": -(-len(items) // size)})

        def find(items, key, value):
            return next(i for i in items if str(i[key]) == str(value))

        if service == "cdn":
            if fake.throttle:
                fake.throttle -= 1
                return send(429, headers=[("Retry-After", "0")])
            return send(200, raw=fake.photos[path])
        if service == "toss":
            return send(404, raw=b'{"code": "NOT_FOUND_PAYMENT"}')

        if path == "/api/categories/search":
            return send(200, [dict(c, subCategories=[s for s in fake.categories if s["parent"] == c["categoryId"]])
                              for c in fake.categories if c["parent"] is None])
        if path == "/api/categories":
            self.claims(admin=True)
            p = self.body(raw, "product/server/src/**/CategoryRequest.java", "Create")
            category = {"categoryId": fake.next_id(), "name": p["name"], "parent": p["parentCategoryId"]}
            fake.categories.append(category)
            return send(200, category["categoryId"])
        if path == "/api/products" and method == "GET":
            self.claims(admin=True)
            return page([p for p in fake.products if str(p["categoryId"]) == query["categoryId"]])
        if path == "/api/products" and method == "POST":
            self.claims(admin=True)
            message = BytesParser(policy=default).parsebytes(
                b"Content-Type: " + self.headers["Content-Type"].encode() + b"\r\n\r\n" + raw)
            parts = {p.get_param("name", header="content-disposition"): p for p in message.iter_parts()}
            assert set(parts) == {"request", "productImg", "detailImg"}, "multipart 파트 {}".format(set(parts))
            assert parts["request"].get_content_type() == "application/json"
            for name in ("productImg", "detailImg"):
                data = parts[name].get_payload(decode=True)
                assert len(data) < 1024 * 1024 and photos.jpeg_size(data), name
            assert len(raw) < 10 * 1024 * 1024
            p = self.body(parts["request"].get_payload(decode=True), "product/server/src/**/ProductRequest.java", "Create")
            product = dict(p, productId="p{}".format(fake.next_id()), soldout=False,
                           originImgUrl="https://cdn.invalid/origin/{}.jpg".format(fake.ids))
            fake.products.append(product)
            return send(200, product["productId"])
        if method == "PATCH" and re.fullmatch(r"/api/products/\w+", path):
            self.claims(admin=True)
            find(fake.products, "productId", path.split("/")[-1])["soldout"] = query["soldout"] == "true"
            return send(200)

        if path == "/api/preorders/search":
            return page(fake.preorders)
        if path == "/api/preorders":
            self.claims(admin=True)
            p = self.body(raw, "product/server/src/**/PreOrderRequest.java", "Create")
            assert find(fake.products, "productId", p["productId"])["stock"] > p["availableQuantity"]
            assert p["startDateTime"] < p["endDateTime"] < p["releaseDateTime"]
            assert "+" not in p["startDateTime"], "LocalDateTime 에 시간대"
            fake.preorders.append(dict(p, preOrderId=fake.next_id(), state="INITIALIZED"))
            return send(200)
        if re.fullmatch(r"/api/preorders/\d+/open", path):
            self.claims(admin=True)
            find(fake.preorders, "preOrderId", path.split("/")[3])["state"] = "OPEN_FOR_ORDER"
            return send(200)

        if path == "/api/events" and method == "GET":
            return page(fake.events)
        if path == "/api/events":
            self.claims(admin=True)
            p = self.body(raw, "promotion/server/src/**/EventRequest.java", "Create")
            assert p["imgUrl"].startswith("https://") and len(p["content"]) <= 255
            fake.events.append(dict(p, id=fake.next_id()))
            return send(200, fake.ids)
        if path == "/api/coupons" and method == "GET":
            self.claims(admin=True)
            return page(fake.coupons[::-1])
        if path == "/api/coupons/event":
            self.claims(admin=True)
            p = self.body(raw, "promotion/server/src/**/CouponRequest.java", "Create")
            find(fake.events, "id", p["eventId"])
            assert p["type"] == "EVENT" and p["discountType"] in ("PRICE", "PERCENTAGE")
            assert p["startDate"].endswith("+09:00") and p["endDate"].endswith("+09:00")
            fake.coupons.append(dict(p, couponId=fake.next_id()))
            return send(200)
        if path == "/api/coupons/me":
            user = self.claims()["userId"]
            return page([{"couponId": c} for u, c in sorted(fake.issued) if u == user])
        if re.fullmatch(r"/api/coupons/event/\d+", path):
            key = (self.claims()["userId"], int(path.split("/")[-1]))
            assert key not in fake.issued, "쿠폰 중복 발급 요청"
            fake.issued.add(key)
            return send(200)

        if path == "/api/auth/sign-in":
            p = self.body(raw, "auth/server/src/**/AuthRequest.java", "SignIn")
            user = fake.users.get(p["username"])
            if not user or user["password"] != p["password"]:
                return send(401)
            claims = {"USER_ID": user["id"], "USER_NAME": p["username"], "USER_ROLE": "ROLE_USER"}
            token = "h." + base64.urlsafe_b64encode(json.dumps(claims).encode()).decode().rstrip("=") + ".s"
            return send(200, headers=[("Set-Cookie", "accessToken={}; Path=/; HttpOnly".format(token))])
        if path == "/api/users/sign-up":
            p = self.body(raw, "user/server/src/**/UserRequest.java", "Create")
            assert p["email"].endswith(".invalid"), "배달 가능한 메일 주소"
            if p["username"] in fake.users:
                return send(409)
            fake.users[p["username"]] = dict(p, id=fake.next_id(), addresses=[])
            return send(200)
        if path.startswith("/api/address"):
            user = next(u for u in fake.users.values() if u["id"] == self.claims()["userId"])
            if method == "GET":
                return send(200, user["addresses"])
            self.body(raw, "user/server/src/**/AddressRequest.java", "Create")
            user["addresses"].append({"id": fake.next_id()})
            return send(200)

        if path == "/api/carts/products":
            user = self.claims()["userId"]
            p = self.body(raw, "order/server/src/**/CartProductRequest.java", "CartProductRequest")
            cart = fake.carts.setdefault(user, {})
            old = cart.get(p["productId"], 0) if method == "POST" else 0
            cart[p["productId"]] = old + p["quantity"]
            return send(200)
        if path == "/api/orders" and method == "POST":
            user = self.claims()["userId"]
            p = self.body(raw, "order/order_dto/src/**/OrderCreateRequest.java", "OrderCreateRequest")
            for item in p["orderProductInfos"]:
                self.shape(item, dto("order/order_dto/src/**/OrderProductInfo.java", "OrderProductInfo"))
                assert fake.carts[user].pop(item["productId"]) == item["quantity"], "장바구니 수량 불일치"
                assert find(fake.products, "productId", item["productId"])["stock"] > 0
            order = {"orderId": fake.next_id(), "userId": user, "orderType": "일반 주문", "orderState": "결제 대기중",
                     "myOrderProducts": p["orderProductInfos"]}
            fake.orders.append(order)
            return send(200, {"orderId": order["orderId"], "checkoutUrl": self.checkout(fake, order)})
        if path == "/api/orders/me":
            user = self.claims()["userId"]
            return page([o for o in fake.orders if o["userId"] == user][::-1])
        if match := re.fullmatch(r"/api/orders/(\d+)(/[\w-]+)?", path):
            order = find(fake.orders, "orderId", match[1])
            assert order["userId"] == self.claims()["userId"]
            if match[2] == "/checkout":
                return send(200, {"checkoutUrl": self.checkout(fake, order)})
            if match[2] == "/purchase-confirm":
                assert order["orderState"] == "배송 완료", order["orderState"]
                order["orderState"] = "구매 확정"
                return send(200)
            return send(200, order)
        if service == "payment" and path == "/payments/success":
            order = find(fake.orders, "orderId", query["paymentKey"].split("_")[1])
            if order["orderState"] == "결제 대기중":
                order["orderState"] = "주문 완료"
                fake.deliveries.append({"deliveryId": fake.next_id(), "orderId": order["orderId"],
                                        "userId": order["userId"], "state": "READY_FOR_SHIPMENT"})
            return send(302, headers=[("Location", "http://front.invalid/checkout/result?status=success")])
        if path == "/api/deliveries/all":
            self.claims(admin=True)
            return page([d for d in fake.deliveries if str(d["userId"]) == query["userId"]])
        if match := re.fullmatch(r"/api/deliveries/(\d+)/(invoice|state/DELIVERED)", path):
            self.claims(admin=True)
            delivery = find(fake.deliveries, "deliveryId", match[1])
            invoice = match[2] == "invoice"
            assert delivery["state"] == ("READY_FOR_SHIPMENT" if invoice else "SHIPPING"), delivery["state"]
            assert not invoice or set(query) == {"courier", "invoiceNumber"}
            delivery["state"] = "SHIPPING" if invoice else "DELIVERED"
            find(fake.orders, "orderId", delivery["orderId"])["orderState"] = "배송중" if invoice else "배송 완료"
            return send(200)

        if path == "/api/reviews" and method == "GET":
            return page([r for r in fake.reviews if r["productId"] == query["productId"]])
        if path == "/api/reviews":
            user = self.claims()["userId"]
            p = self.body(raw, "review/server/src/**/ReviewRequest.java", "Create")
            order = find(fake.orders, "orderId", p["orderId"])
            assert order["userId"] == user and order["orderState"] == "구매 확정"
            assert not any(r["productId"] == p["productId"] and r["userId"] == user for r in fake.reviews), "리뷰 중복"
            fake.reviews.append(dict(p, userId=user))
            return send(200)
        raise AssertionError("없는 경로")

    def checkout(self, fake, order):
        return "http://{}/checkout?paymentKey=mock_{}".format(fake.checkout_host, order["orderId"])


class Base(unittest.TestCase):
    small = False

    def setUp(self):
        self.server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        self.server.fake = self.fake = Fake()
        self.server.violations = []
        threading.Thread(target=self.server.serve_forever, args=(0.05,), daemon=True).start()
        self.addCleanup(self.server.server_close)
        self.addCleanup(self.server.shutdown)
        base = "http://127.0.0.1:{}".format(self.server.server_port)
        cache = tempfile.TemporaryDirectory()
        self.addCleanup(cache.cleanup)

        with open(demo.CATALOG, encoding="utf-8") as f:
            self.data = json.load(f)
        with open(photos.MANIFEST, encoding="utf-8") as f:
            self.manifest = json.load(f)
        if self.small:
            self.data = sample(self.data)
        self.fake_manifest = copy.deepcopy(self.manifest)
        for photo in self.fake_manifest:
            content = jpeg(tail=photo["id"].encode())
            self.fake.photos["/" + photo["id"]] = content
            photo.update(image_url="{}/cdn/{}".format(base, photo["id"]), sha256=hashlib.sha256(content).hexdigest())

        self.patch(demo, "SERVICE_URL", base + "/{}")
        self.patch(demo, "TOSS_URL", base + "/toss")
        self.patch(demo, "WAIT_SECONDS", 0)
        self.patch(photos, "CACHE_DIR", cache.name)
        self.patch(photos, "PAUSE_SECONDS", 0)
        old = os.environ.get("PAYMENT_TOSS_BASE_URL")
        self.addCleanup(lambda: os.environ.pop("PAYMENT_TOSS_BASE_URL", None) if old is None
                        else os.environ.update(PAYMENT_TOSS_BASE_URL=old))
        os.environ["PAYMENT_TOSS_BASE_URL"] = base + "/toss"

    def patch(self, module, name, value):
        self.addCleanup(setattr, module, name, getattr(module, name))
        setattr(module, name, value)

    def seed(self):
        seeder = demo.Seeder(self.data, self.fake_manifest, PASSWORD)
        with contextlib.redirect_stdout(io.StringIO()) as out:
            seeder.run()
        self.assertEqual(self.server.violations, [])
        return seeder.counts, out.getvalue()

    def state(self):
        f = self.fake
        return {k: len(getattr(f, k)) for k in
                ("categories", "products", "preorders", "events", "coupons", "users", "orders", "reviews", "issued")}

    def assert_complete(self):
        products, users = len(self.data["products"]), len(self.data["users"])
        reviews = sum(len(p.get("reviews", [])) for p in self.data["products"])
        state = self.state()
        events = len(self.data["events"])
        self.assertEqual(
            (state["products"], state["preorders"], state["events"], state["coupons"], state["users"],
             state["orders"], state["reviews"], state["issued"]),
            (products, len(self.data["preorders"]), events, events, users, reviews, reviews, users * events))
        self.assertTrue(all(p["state"] == "OPEN_FOR_ORDER" for p in self.fake.preorders))
        self.assertEqual([p["productName"] for p in self.fake.products if p["soldout"]],
                         [p["name"] for p in self.data["products"] if p["stock"] == 0])


class FullDataTest(Base):
    def test_full_run_then_second_run_creates_nothing(self):
        counts, out = self.seed()
        self.assertEqual(counts["실패"], 0, out)
        self.assert_complete()
        self.assertIn("NEW", self.fake.products[-1]["tags"])

        before, self.fake.log = self.state(), []
        counts, out = self.seed()
        self.assertEqual((counts["생성"], counts["실패"]), (0, 0), out)
        self.assertEqual(self.state(), before)
        writes = [(m, p) for m, _, p in self.fake.log if m != "GET" and p != "/api/auth/sign-in"]
        self.assertEqual(writes, [])



class SeedTest(Base):
    small = True

    def test_interrupted_runs_resume_without_duplicates(self):
        cases = [
            ("POST", "/api/products", 4, "before"), ("POST", "/api/products", 4, "after"),
            ("POST", "/api/preorders", 0, "after"), ("PATCH", r"/api/preorders/\d+/open", 0, "before"),
            ("POST", "/api/events", 1, "after"), ("POST", "/api/coupons/event", 1, "after"),
            ("POST", "/api/users/sign-up", 2, "after"), ("POST", "/api/orders", 0, "before"), ("POST", "/api/orders", 0, "after"),
            ("GET", "/payments/success", 0, "before"), ("PATCH", r"/api/deliveries/\d+/invoice", 0, "after"),
            ("PATCH", r"/api/deliveries/\d+/state/DELIVERED", 0, "before"),
            ("PATCH", r"/api/orders/\d+/purchase-confirm", 0, "after"), ("POST", "/api/reviews", 0, "after"),
        ]
        for method, path, skip, when in cases:
            with self.subTest(path=path, when=when):
                fresh = Fake()
                fresh.photos = self.fake.photos
                self.server.fake = self.fake = fresh
                fresh.faults[method, path] = [skip, when]
                counts, out = self.seed()
                self.assertFalse(fresh.faults, "장애가 일어나지 않음")
                counts, out = self.seed()
                self.assertEqual(counts["실패"], 0, out)
                self.assert_complete()

    def test_no_order_without_fake_toss(self):
        for value in (None, "https://api.tosspayments.com"):
            os.environ.pop("PAYMENT_TOSS_BASE_URL", None)
            if value:
                os.environ["PAYMENT_TOSS_BASE_URL"] = value
            counts, out = self.seed()
            self.assertEqual(counts["실패"], 1, out)
            self.assertIn("가짜 Toss", out)
        paths = [p for _, _, p in self.fake.log]
        self.assertFalse([p for p in paths if p.startswith(("/api/orders", "/api/carts", "/payments"))])
        self.assertEqual(self.state()["products"], len(self.data["products"]))

    def test_real_checkout_url_is_never_paid(self):
        self.fake.checkout_host = "pay.invalid"
        counts, out = self.seed()
        self.assertEqual(counts["실패"], 1, out)
        self.assertEqual(self.state()["orders"], 1)
        self.assertNotIn("/payments/success", [p for _, _, p in self.fake.log])


class PhotoTest(Base):
    def fetch(self, content, sha256=None):
        self.fake.photos["/x"] = content
        url = self.fake_manifest[0]["image_url"].rsplit("/", 1)[0] + "/x"
        return photos.fetch({"id": "x", "image_url": url, "sha256": sha256 or hashlib.sha256(content).hexdigest()})

    def test_retries_after_429_then_uses_cache(self):
        self.fake.throttle = 2
        path = self.fetch(jpeg())
        self.fake.log = []
        self.assertEqual(self.fetch(jpeg()), path)
        self.assertEqual(self.fake.log, [])

    def test_rejects_bad_photos(self):
        for content, sha256, reason in [
            (jpeg(), "0" * 64, "sha256"), (b"\x89PNG", None, "JPEG"), (jpeg(599, 900), None, "짧은 변"),
            (jpeg(tail=b"0" * photos.MAX_BYTES), None, "바이트"),
        ]:
            with self.subTest(reason=reason), self.assertRaisesRegex(photos.PhotoError, reason):
                self.fetch(content, sha256)
            self.assertEqual(os.listdir(photos.CACHE_DIR), [])

    def test_changed_cache_file_is_not_replaced(self):
        path = self.fetch(jpeg())
        with open(path, "ab") as f:
            f.write(b"x")
        with self.assertRaisesRegex(photos.PhotoError, "sha256"):
            self.fetch(jpeg())


class ValidateTest(Base):
    def test_committed_data_is_valid(self):
        self.assertEqual(demo.validate(self.data, self.manifest), [])

    def test_bad_entries_are_reported(self):
        first, second = self.data["products"][:2]
        second["name"] = first["name"]
        first.update(photo="nope", price=12345, size="250")
        errors = "\n".join(demo.validate(self.data, self.manifest))
        for word in ("중복", "사진 id", "가격", "사이즈"):
            self.assertIn(word, errors)


if __name__ == "__main__":
    unittest.main()
