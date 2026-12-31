package com.omisys.product.product_dto;

import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

@Getter
@NoArgsConstructor
public class ProductDto {

    private UUID productId;
    private String productName;
    private String thumbnailImgUrl;
    private BigDecimal originalPrice;
    private BigDecimal discountedPrice;
    private Double discountPercent;
    private int stock;
    private List<String> tags;
    private boolean soldout;
    private int limitCountPerUser;
    private String mainColor;
    private String size;

    @Builder
    public ProductDto(
            UUID productId,
            String productName,
            String thumbnailImgUrl,
            BigDecimal originalPrice,
            BigDecimal discountedPrice,
            Double discountPercent,
            int stock,
            List<String> tags,
            boolean isCoupon,
            boolean soldout,
            int limitCountPerUser,
            String mainColor,
            String size) {
        this.productId = productId;
        this.productName = productName;
        this.thumbnailImgUrl = thumbnailImgUrl;
        this.originalPrice = originalPrice;
        this.discountedPrice = discountedPrice;
        this.discountPercent = discountPercent;
        this.stock = stock;
        this.tags = tags;
        this.soldout = soldout;
        this.limitCountPerUser = limitCountPerUser;
        this.mainColor = mainColor;
        this.size = size;
    }
}
