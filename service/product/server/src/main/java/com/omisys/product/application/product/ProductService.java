package com.omisys.product.application.product;

import com.omisys.product.application.dto.ImgDto;
import com.omisys.product.domain.model.OrderStock;
import com.omisys.product.domain.model.OrderStockStatus;
import com.omisys.product.domain.model.Product;
import com.omisys.product.domain.model.SortOption;
import com.omisys.product.domain.repository.jpa.OrderStockRepository;
import com.omisys.product.domain.repository.jpa.ProductRepository;
import com.omisys.product.exception.ProductErrorCode;
import com.omisys.product.exception.ProductException;
import com.omisys.product.infrastructure.client.ReviewClient;
import com.omisys.product.presentation.request.ProductRequest;
import com.omisys.product.presentation.response.ProductDetailResponse;
import com.omisys.product.presentation.response.ProductResponse;
import com.omisys.product.product_dto.ProductDto;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Slf4j(topic = "ProductService")
public class ProductService {

    private final ProductRepository productRepository;
    private final OrderStockRepository orderStockRepository;
    private final ReviewClient reviewClient;

    @Transactional
    public ProductResponse createProduct(ProductRequest.Create request, ImgDto imgDto) {
        Product newProduct = ProductMapper.toEntity(request, imgDto);
        Product savedProduct = productRepository.save(newProduct);
        return ProductResponse.fromEntity(savedProduct);
    }

    @Transactional
    public ProductResponse updateProduct(
            ProductRequest.Update request,
            Product savedProduct,
            ImgDto imgDto) {
        ProductMapper.updateProduct(request, savedProduct, imgDto);
        return ProductResponse.fromEntity(savedProduct);
    }

    @Transactional
    public ProductResponse updateStatus(UUID productId, boolean status) {
        Product product = getSavedProduct(productId);
        product.setSoldout(status);
        productRepository.save(product);
        return ProductResponse.fromEntity(product);
    }

    @Transactional
    public ProductResponse deleteProduct(UUID productId) {
        Product product = getSavedProduct(productId);
        product.isDelete();
        productRepository.save(product);
        return ProductResponse.fromEntity(product);
    }

    /** 같은 주문번호의 차감은 한 번만 적용하고, 이미 복구된 주문의 늦은 차감은 거절한다. */
    @Transactional
    public void reduceStock(String orderNo, Map<String, Integer> productQuantities) {
        Optional<OrderStock> processed = orderStockRepository.findById(orderNo);
        if (processed.isPresent()) {
            if (processed.get().getStatus() == OrderStockStatus.RESTORED) {
                throw new ProductException(ProductErrorCode.STOCK_ALREADY_RESTORED);
            }
            return;
        }
        log.info(productQuantities.toString());
        productQuantities.forEach((productId, value) -> {
            log.info(productId, value);
            int reduceCount = value;
            Product product = getSavedProduct(UUID.fromString(productId));
            validateProductStock(product, reduceCount);
            product.updateStock(reduceCount);
            productRepository.save(product);
        });
        orderStockRepository.save(new OrderStock(orderNo, OrderStockStatus.DEDUCTED));
    }

    /** 같은 주문번호의 복구는 한 번만 적용한다. */
    @Transactional
    public void rollbackStock(String orderNo, Map<String, Integer> productQuantities, boolean orderCommitted) {
        if (orderStockRepository.existsById(orderNo)) {
            if (orderStockRepository.markRestored(orderNo) == 1) {
                restoreStock(productQuantities);
            }
            return;
        }
        // 기록이 없을 때: 커밋된 주문이면 기록 도입 전에 차감된 주문이고, 아니면 차감이 아직 도착하지 않은 주문이다
        if (orderCommitted) {
            restoreStock(productQuantities);
        }
        orderStockRepository.save(new OrderStock(orderNo, OrderStockStatus.RESTORED));
    }

    // 판매 중단(삭제)된 상품 때문에 주문 취소가 영영 실패하지 않도록 삭제 여부와 무관하게 복구한다
    private void restoreStock(Map<String, Integer> productQuantities) {
        productQuantities.forEach((productId, rollbackCount) ->
                productRepository.findById(UUID.fromString(productId)).ifPresentOrElse(product -> {
                    product.rollbackStock(rollbackCount);
                    productRepository.save(product);
                }, () -> log.error("재고를 복구할 상품이 없음: productId={} quantity={}", productId, rollbackCount)));
    }

    public ProductDetailResponse getProductDetail(UUID productId) {
        ProductResponse product = ProductResponse.fromEntity(getSavedProduct(productId));
        var reviews = reviewClient.getReviews(productId.toString(), 0, 10);
        return ProductDetailResponse.of(product, reviews);
    }

    public ProductResponse getProduct(UUID productId) {
        return ProductResponse.fromEntity(getSavedProduct(productId));
    }

    public Page<ProductResponse> getProductList(
            int page,
            int size,
            Long categoryId,
            String brandName,
            Long minPrice,
            Long maxPrice,
            String productSize,
            String mainColor,
            String sortOption) {
        SortOption sort = SortOption.valueOf(sortOption.toUpperCase());
        Sort.Direction direction =
                sort.getOrder().name().contains("Asc") ? Sort.Direction.ASC : Sort.Direction.DESC;
        Pageable pageable = PageRequest.of(page, size, Sort.by(direction, sort.getField()));
        Page<Product> products =
                productRepository.findAllByFilters(
                        categoryId,
                        brandName,
                        minPrice == null ? null : BigDecimal.valueOf(minPrice),
                        maxPrice == null ? null : BigDecimal.valueOf(maxPrice),
                        productSize,
                        mainColor,
                        pageable);
        return products.map(ProductResponse::fromEntity);
    }

    public List<ProductDto> getProductList(List<String> productIds) {
        return productIds.stream()
                .map(productId -> getSavedProduct(UUID.fromString(productId)))
                .map(ProductMapper::fromEntity)
                .toList();
    }

    public Product getSavedProduct(UUID productId) {
        return productRepository
                .findByProductIdAndIsDeletedFalse(productId)
                .orElseThrow(() -> new ProductException(ProductErrorCode.NOT_FOUND_PRODUCT));
    }

    private void validateProductStock(Product product, int reduceCount) {
        if (product.getStock() < reduceCount) {
            throw new ProductException(ProductErrorCode.STOCK_NOT_AVAILABLE);
        }
    }
}
