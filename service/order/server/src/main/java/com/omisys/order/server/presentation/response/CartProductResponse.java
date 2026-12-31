package com.omisys.order.server.presentation.response;

import com.omisys.product.product_dto.ProductDto;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;

@Getter
@NoArgsConstructor
@AllArgsConstructor
public class CartProductResponse {

    private String productId;
    private Integer quantity;

    private String name;
    private String thumbnailImgUrl;
    private BigDecimal originalPrice;
    private BigDecimal discountedPrice;
    private Double discountPercent;
    private Integer stock;
    private Boolean soldOut;
    /** 상품에 저장된 값 그대로다. 주문 생성에서는 아직 검사하지 않는다 */
    private Integer limitCountPerUser;
    private String color;
    private String size;

    public static CartProductResponse from(ProductDto product, Integer quantity) {
        return new CartProductResponse(
                product.getProductId().toString(),
                quantity,
                product.getProductName(),
                product.getThumbnailImgUrl(),
                product.getOriginalPrice(),
                product.getDiscountedPrice(),
                product.getDiscountPercent(),
                product.getStock(),
                product.isSoldout() || product.getStock() <= 0,
                product.getLimitCountPerUser(),
                product.getMainColor(),
                product.getSize());
    }

}
