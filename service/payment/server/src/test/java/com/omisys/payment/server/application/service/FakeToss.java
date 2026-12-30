package com.omisys.payment.server.application.service;

import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;

/** 로컬 HTTP로 띄우는 Toss 대역. 응답 코드·본문·타임아웃을 실제 RestTemplate 경로로 확인한다. */
class FakeToss implements AutoCloseable {

    record Reply(int status, String body, long delayMillis) {
        static Reply of(int status, String body) {
            return new Reply(status, body, 0);
        }

        static Reply status(String paymentStatus) {
            return of(200, "{\"paymentKey\":\"key1\",\"status\":\"" + paymentStatus + "\"}");
        }

        static Reply error(int status, String code) {
            return of(status, "{\"code\":\"" + code + "\",\"message\":\"m\"}");
        }
    }

    volatile Reply lookup = Reply.status("READY");
    volatile Reply confirm = Reply.status("DONE");
    volatile Reply cancel = Reply.status("CANCELED");
    final List<String> calls = new CopyOnWriteArrayList<>();
    private final HttpServer server;

    FakeToss() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newCachedThreadPool());
        server.createContext("/v1/payments/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            String kind = path.endsWith("/confirm") ? "confirm" : path.endsWith("/cancel") ? "cancel" : "lookup";
            calls.add(kind);
            exchange.getRequestBody().readAllBytes();
            Reply reply = switch (kind) {
                case "confirm" -> confirm;
                case "cancel" -> cancel;
                default -> lookup;
            };
            try {
                Thread.sleep(reply.delayMillis());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            byte[] body = reply.body().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(reply.status(), body.length == 0 ? -1 : body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
    }

    String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/v1/payments";
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
