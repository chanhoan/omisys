package com.omisys.product.application.product;

import com.omisys.product.application.preorder.DistributedLockComponent;
import com.omisys.product.exception.ProductErrorCode;
import com.omisys.product.exception.ProductException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.Map;
import java.util.Set;

@Service
@Slf4j
@RequiredArgsConstructor
// 트랜잭션은 ProductService 메서드가 락 안에서 시작·커밋한다. 여기서 트랜잭션을 열면 락 해제 후에 커밋되어 lost update가 생긴다
public class ProductLockService {

    private final DistributedLockComponent lockComponent;
    private final ProductService productService;

    public void reduceStock(String orderNo, Map<String, Integer> productQuantities) {
        validateRequest(orderNo, productQuantities);
        Set<String> productIds = productQuantities.keySet();
        lockComponent.executeForMultipleProducts(
                productIds.stream().map("stockLock_%s"::formatted).toList(),
                3000,
                3000,
                3,
                3000,
                () -> {
                    productService.reduceStock(orderNo, productQuantities);
                });
    }

    public void rollbackStock(String orderNo, Map<String, Integer> productQuantities, boolean orderCommitted) {
        validateRequest(orderNo, productQuantities);
        Set<String> productIds = productQuantities.keySet();
        lockComponent.executeForMultipleProducts(
                productIds.stream().map("stockLock_%s"::formatted).toList(),
                3000,
                3000,
                3,
                3000,
                () -> {
                    productService.rollbackStock(orderNo, productQuantities, orderCommitted);
                });
    }

    // 주문번호 없이 보내는 이전 버전 order의 요청은 중복 적용을 막을 수 없어 재고를 건드리기 전에 거절한다
    private void validateRequest(String orderNo, Map<String, Integer> productQuantities) {
        if (orderNo == null || orderNo.isBlank() || productQuantities == null || productQuantities.isEmpty()) {
            throw new ProductException(ProductErrorCode.INVALID_STOCK_REQUEST);
        }
    }

}
