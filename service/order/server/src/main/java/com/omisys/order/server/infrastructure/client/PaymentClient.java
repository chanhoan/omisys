package com.omisys.order.server.infrastructure.client;

import com.omisys.order.server.infrastructure.client.fallback.PaymentClientFallback;
import com.omisys.payment.payment_dto.dto.PaymentInternalDto;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;

@FeignClient(name = "payment", fallback = PaymentClientFallback.class)
public interface PaymentClient {

    @PostMapping("/internal/payments")
    PaymentInternalDto.Created payment(@RequestBody PaymentInternalDto.Create createRequest);

    @PostMapping("/internal/payments/checkout")
    PaymentInternalDto.Checkout checkout(@RequestBody PaymentInternalDto.Create checkoutRequest);

    @PostMapping("/internal/payments/cancel")
    PaymentInternalDto.SettleResult cancelPayment(@RequestBody PaymentInternalDto.Cancel cancelRequest);

    @PostMapping("/internal/payments/{orderId}/expire")
    PaymentInternalDto.SettleResult expirePayment(@PathVariable(name = "orderId") Long orderId);

    @GetMapping("/internal/payments/{orderId}")
    PaymentInternalDto.Get getPayment(@PathVariable(name = "orderId") Long orderId);

}