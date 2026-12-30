package com.omisys.order.server.infrastructure.client;

import com.omisys.order.server.infrastructure.client.fallback.ProductClientFallback;
import com.omisys.product.product_dto.ProductDto;
import com.omisys.product.product_dto.StockDto;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;

import java.util.List;

@FeignClient(name = "product", fallback = ProductClientFallback.class)
public interface ProductClient {

    @GetMapping("/internal/products")
    List<ProductDto> getProductList(@RequestParam(name = "productIds") List<String> productIds);

    @PostMapping("/internal/products/reduce-stock")
    void updateStock(@RequestBody StockDto.Reduce request);

    @PostMapping("/internal/products/rollback-stock")
    void rollbackStock(@RequestBody StockDto.Rollback request);

}