package com.omisys.order.server.infrastructure.client.fallback;

import com.omisys.order.server.exception.OrderErrorCode;
import com.omisys.order.server.exception.OrderException;
import com.omisys.order.server.infrastructure.client.ProductClient;
import com.omisys.product.product_dto.ProductDto;
import com.omisys.product.product_dto.StockDto;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.List;

@Slf4j
@Component
public class ProductClientFallback implements ProductClient {

    @Override
    public List<ProductDto> getProductList(List<String> productIds) {
        log.error("[CB] ProductClient.getProductList 호출 실패 - productIds={}", productIds);
        throw new OrderException(OrderErrorCode.SERVICE_UNAVAILABLE);
    }

    @Override
    public void updateStock(StockDto.Reduce request) {
        log.error("[CB] ProductClient.updateStock 호출 실패 - orderNo={}, quantities={}",
                request.getOrderNo(), request.getProductQuantities());
        throw new OrderException(OrderErrorCode.SERVICE_UNAVAILABLE);
    }

    @Override
    public void rollbackStock(StockDto.Rollback request) {
        // 숨기면 재고를 잃은 채 주문이 취소된다. OrderRollbackService는 단계별로 잡아 다음 보상을 이어간다
        log.error("[CB] ProductClient.rollbackStock 호출 실패 - orderNo={}, quantities={}",
                request.getOrderNo(), request.getProductQuantities());
        throw new OrderException(OrderErrorCode.SERVICE_UNAVAILABLE);
    }
}
