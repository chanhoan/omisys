package com.omisys.order.server.domain.repository;

import static org.assertj.core.api.Assertions.assertThat;

import com.omisys.order.server.domain.model.Order;
import com.omisys.order.server.domain.model.OrderProduct;
import com.omisys.order.server.domain.model.vo.OrderState;
import com.omisys.order.server.domain.model.vo.OrderType;
import com.omisys.order.server.presentation.response.OrderResponse;
import com.querydsl.jpa.impl.JPAQueryFactory;
import jakarta.persistence.EntityManager;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import org.hibernate.SessionFactory;
import org.hibernate.boot.model.naming.CamelCaseToUnderscoresNamingStrategy;
import org.hibernate.cfg.Configuration;
import org.hibernate.resource.jdbc.spi.StatementInspector;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.BeanUtils;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.test.util.ReflectionTestUtils;

/** 메모리 H2 에 실제로 조회해 페이지 내용과 SQL 을 본다. */
class OrderRepositoryPagingTest {

    private static final LocalDateTime DAY = LocalDateTime.of(2026, 1, 1, 0, 0);
    private static final List<String> SQL = new ArrayList<>();

    private static SessionFactory factory;
    private static Long first;
    private static Long second;
    private static Long mouseOnly;
    private static Long latest;
    private static Long otherUsers;

    private EntityManager em;
    private OrderRepositoryImpl repository;

    @BeforeAll
    static void setUpData() {
        Configuration configuration = new Configuration()
                .addAnnotatedClass(Order.class)
                .addAnnotatedClass(OrderProduct.class)
                .setPhysicalNamingStrategy(new CamelCaseToUnderscoresNamingStrategy())
                .setProperty("hibernate.connection.url", "jdbc:h2:mem:paging;DB_CLOSE_DELAY=-1")
                .setProperty("hibernate.hbm2ddl.auto", "create");
        configuration.getProperties().put("hibernate.session_factory.statement_inspector",
                (StatementInspector) sql -> {
                    SQL.add(sql);
                    return sql;
                });
        factory = configuration.buildSessionFactory();

        factory.inTransaction(session -> {
            first = save(session, 1L, OrderState.COMPLETED, 1, false, "key-a:Keyboard", "mouse:Mouse");
            second = save(session, 1L, OrderState.CANCELED, 2, false,
                    "key-a:KEYBOARD pro", "key-a:keyboard mini", "mouse:Mouse");
            mouseOnly = save(session, 1L, OrderState.COMPLETED, 3, false, "mouse:Mouse");
            save(session, 1L, OrderState.COMPLETED, 4, false); // 상품 없는 주문
            save(session, 1L, OrderState.COMPLETED, 5, true, "key-a:Keyboard"); // 삭제된 주문
            latest = save(session, 1L, OrderState.COMPLETED, 6, false, "key-b:Keyboard");
            otherUsers = save(session, 2L, OrderState.COMPLETED, 7, false, "key-a:Keyboard");
        });
    }

    @AfterAll
    static void closeFactory() {
        factory.close();
    }

    @BeforeEach
    void openEntityManager() {
        em = factory.createEntityManager();
        repository = new OrderRepositoryImpl(new JPAQueryFactory(em));
        SQL.clear();
    }

    @Test
    @DisplayName("LIMIT 는 SQL 에 걸리고, 빈 페이지는 주문을 읽지 않는다")
    void pages_in_sql() {
        repository.getMyOrder(PageRequest.of(0, 2), 1L, null, null);
        assertThat(SQL).hasSize(3);
        // DISTINCT 는 MySQL 의 깊은 페이지에서 틀린 주문을 돌려줘 GROUP BY 로 중복을 없앤다
        assertThat(SQL.get(0)).contains("group by", "fetch first").doesNotContain("distinct");

        SQL.clear();
        repository.getAllOrder(PageRequest.of(9, 2), null, null, null, null, null);
        assertThat(SQL).hasSize(2);
        assertThat(SQL.get(0)).contains("fetch first");
    }

    @Test
    @DisplayName("내 주문: 최신순이며 상품 없는 주문과 삭제된 주문은 빠진다")
    void my_orders() {
        assertMine(0, null, 4, List.of(latest + "[key-b]", mouseOnly + "[mouse]"));
        assertMine(1, null, 4, List.of(second + "[key-a, key-a, mouse]", first + "[key-a, mouse]"));
        assertMine(2, null, 4, List.of());
    }

    @Test
    @DisplayName("내 주문 검색: 일치하는 상품만 담기고, 일치 상품이 여럿인 주문도 한 건이다")
    void my_orders_by_keyword() {
        assertMine(0, "keyboard", 3, List.of(latest + "[key-b]", second + "[key-a, key-a]"));
        assertMine(1, "keyboard", 3, List.of(first + "[key-a]"));
    }

    @Test
    @DisplayName("전체 주문: 상품 필터는 일치하는 상품만 담고, 다른 필터와 함께 걸린다")
    void all_orders() {
        assertAll(0, null, "key-a", null, 3, List.of(otherUsers + "[key-a]", second + "[key-a, key-a]"));
        assertAll(1, null, "key-a", null, 3, List.of(first + "[key-a]"));
        assertAll(0, 1L, "key-a", OrderState.COMPLETED, 1, List.of(first + "[key-a]"));
        assertAll(0, null, null, OrderState.CANCELED, 1, List.of(second + "[key-a, key-a, mouse]"));
        assertAll(2, null, null, null, 5, List.of(first + "[key-a, mouse]"));

        Page<Order> between = repository.getAllOrder(
                PageRequest.of(0, 10), null, null, null, DAY.plusDays(3), DAY.plusDays(6));
        assertThat(between.getContent()).extracting(Order::getOrderId).containsExactly(latest, mouseOnly);
    }

    @Test
    @DisplayName("내 주문: 상태 필터는 DB에서 걸려 전체 건수도 맞다")
    void my_orders_by_state() {
        assertPage(repository.getMyOrder(PageRequest.of(0, 2), 1L, null, OrderState.CANCELED), 1,
                List.of(second + "[key-a, key-a, mouse]"));
        assertPage(repository.getMyOrder(PageRequest.of(1, 2), 1L, null, OrderState.COMPLETED), 3,
                List.of(first + "[key-a, mouse]"));
    }

    private void assertMine(int page, String keyword, long total, List<String> expected) {
        assertPage(repository.getMyOrder(PageRequest.of(page, 2), 1L, keyword, null), total, expected);
    }

    private void assertAll(int page, Long userId, String productId, OrderState state, long total,
                           List<String> expected) {
        assertPage(repository.getAllOrder(PageRequest.of(page, 2), userId, productId, state, null, null),
                total, expected);
    }

    /** EntityManager 를 닫고 응답을 만들어, 상품을 주문마다 다시 읽지 않는지도 본다. */
    private void assertPage(Page<Order> page, long total, List<String> expected) {
        em.close();
        em = factory.createEntityManager();
        repository = new OrderRepositoryImpl(new JPAQueryFactory(em));

        assertThat(page.getTotalElements()).isEqualTo(total);
        assertThat(page.getContent())
                .extracting(order -> order.getOrderId() + ""
                        + OrderResponse.AllOrderGetResponse.from(order).getProductIds().stream().sorted().toList())
                .containsExactlyElementsOf(expected);
    }

    private static Long save(org.hibernate.Session session, Long userId, OrderState state, int day,
                             boolean deleted, String... products) {
        Order order = BeanUtils.instantiateClass(constructor(Order.class));
        set(order, "userId", userId);
        set(order, "orderNo", "no-" + day);
        set(order, "type", OrderType.STANDARD);
        set(order, "state", state);
        set(order, "totalQuantity", products.length);
        for (String amount : List.of("totalAmount", "shippingAmount", "totalRealAmount", "pointPrice",
                "couponPrice")) {
            set(order, amount, BigDecimal.ZERO);
        }
        for (String text : List.of("addressAlias", "recipient", "phoneNumber", "zipcode", "shippingAddress")) {
            set(order, text, "x");
        }
        set(order, "isDeleted", deleted);
        set(order, "createdAt", DAY.plusDays(day));
        session.persist(order);

        for (String product : products) {
            String[] idAndName = product.split(":");
            session.persist(OrderProduct.createOrderProduct(
                    idAndName[0], BigDecimal.TEN, idAndName[1], 1, null, order));
        }
        return order.getOrderId();
    }

    private static <T> java.lang.reflect.Constructor<T> constructor(Class<T> type) {
        try {
            return type.getDeclaredConstructor();
        } catch (NoSuchMethodException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void set(Order order, String field, Object value) {
        ReflectionTestUtils.setField(order, field, value);
    }
}
