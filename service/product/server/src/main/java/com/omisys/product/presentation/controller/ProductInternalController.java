package com.omisys.product.presentation.controller;

import com.omisys.product.application.product.ProductLockService;
import com.omisys.product.application.product.ProductService;
import com.omisys.product.product_dto.ProductDto;
import com.omisys.product.product_dto.StockDto;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/internal/products")
@RequiredArgsConstructor
public class ProductInternalController {

    private final ProductService productService;
    private final ProductLockService productLockService;

    @GetMapping
    public List<ProductDto> getProductList(
            @RequestParam(name = "productIds") List<String> productIds) {
        return productService.getProductList(productIds);
    }

    @PostMapping("/reduce-stock")
    public void updateStock(@RequestBody StockDto.Reduce request) {
        productLockService.reduceStock(request.getOrderNo(), request.getProductQuantities());
    }

    @PostMapping("/rollback-stock")
    public void rollbackStock(@RequestBody StockDto.Rollback request) {
        productLockService.rollbackStock(
                request.getOrderNo(), request.getProductQuantities(), request.isOrderCommitted());
    }

}
