package com.omisys.order.server.domain.repository;

import static com.omisys.order.server.domain.model.QOrder.order;
import static com.omisys.order.server.domain.model.QOrderProduct.orderProduct;

import com.omisys.order.server.domain.model.Order;
import com.omisys.order.server.domain.model.vo.OrderState;
import com.querydsl.core.BooleanBuilder;
import com.querydsl.jpa.impl.JPAQueryFactory;
import java.time.LocalDateTime;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;

@RequiredArgsConstructor
public class OrderRepositoryImpl implements OrderRepositoryCustom {

    private final JPAQueryFactory queryFactory;

    @Override
    public Page<Order> getMyOrder(Pageable pageable, Long userId, String keyword, OrderState state) {
        BooleanBuilder predicate = new BooleanBuilder(order.userId.eq(userId));
        if (keyword != null && !keyword.trim().isEmpty()) {
            predicate.and(orderProduct.productName.containsIgnoreCase(keyword));
        }
        if (state != null) predicate.and(order.state.eq(state));

        List<Order> orders = findPage(pageable, predicate);

        Long totalSize = queryFactory.select(order.countDistinct())
                .from(order)
                .join(order.orderProducts, orderProduct)
                .where(predicate)
                .fetchOne();

        long totalElements = (totalSize != null) ? totalSize : 0;
        return new PageImpl<>(orders, pageable, totalElements);
    }

    @Override
    public Page<Order> getAllOrder(Pageable pageable, Long orderUserId, String productId, OrderState state,
                                    LocalDateTime from, LocalDateTime to) {
        BooleanBuilder predicate = new BooleanBuilder();
        if (orderUserId != null) predicate.and(order.userId.eq(orderUserId));
        if (productId != null && !productId.trim().isEmpty()) predicate.and(orderProduct.productId.eq(productId));
        if (state != null) predicate.and(order.state.eq(state));
        if (from != null) predicate.and(order.createdAt.goe(from));
        if (to != null) predicate.and(order.createdAt.loe(to));

        List<Order> orders = findPage(pageable, predicate);

        Long totalSize = queryFactory.select(order.countDistinct())
                .from(order)
                .join(order.orderProducts, orderProduct)
                .where(predicate)
                .fetchOne();

        long totalElements = (totalSize != null) ? totalSize : 0;
        return new PageImpl<>(orders, pageable, totalElements);
    }

    // 컬렉션을 fetch join 하면서 limit 를 걸면 Hibernate 가 전부 읽어 메모리에서 자른다. 주문 ID 만 먼저 자른다
    private List<Order> findPage(Pageable pageable, BooleanBuilder predicate) {
        // DISTINCT 로 바꾸지 않는다: MySQL 8.0 은 깊은 offset 에서 ORDER BY 와 다른 행을 돌려준다
        List<Long> orderIds = queryFactory.select(order.orderId)
                .from(order)
                .join(order.orderProducts, orderProduct)
                .where(predicate)
                .groupBy(order.orderId)
                .orderBy(order.orderId.desc())
                .offset(pageable.getOffset())
                .limit(pageable.getPageSize())
                .fetch();
        if (orderIds.isEmpty()) {
            return List.of();
        }
        // 검색 조건을 다시 걸어, 상품 조건이 있으면 일치하는 상품만 담는다
        return queryFactory.selectFrom(order)
                .join(order.orderProducts, orderProduct).fetchJoin()
                .where(order.orderId.in(orderIds), predicate)
                .orderBy(order.orderId.desc())
                .fetch();
    }
}