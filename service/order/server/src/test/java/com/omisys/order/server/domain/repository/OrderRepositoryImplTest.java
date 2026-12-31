package com.omisys.order.server.domain.repository;

import com.querydsl.jpa.JPQLTemplates;
import com.querydsl.jpa.impl.JPAQueryFactory;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** DB 없이 만들어진 JPQL 만 본다. */
class OrderRepositoryImplTest {

    private static final PageRequest PAGE = PageRequest.of(0, 10, Sort.by("createdAt"));

    private final EntityManager em = mock(EntityManager.class, RETURNS_DEEP_STUBS);
    private final OrderRepositoryImpl repository =
            new OrderRepositoryImpl(new JPAQueryFactory(JPQLTemplates.DEFAULT, () -> em));

    @Test
    @DisplayName("내 주문은 주문 번호 내림차순이고, 상품이 여럿인 주문도 총계에 한 번만 센다")
    void my_orders() {
        assertSortedAndCountedOnce(() -> repository.getMyOrder(PAGE, 1L, "키보드", null));
    }

    @Test
    @DisplayName("전체 주문은 주문 번호 내림차순이고, 상품이 여럿인 주문도 총계에 한 번만 센다")
    void all_orders() {
        assertSortedAndCountedOnce(() -> repository.getAllOrder(PAGE, null, null, null, null, null));
    }

    private void assertSortedAndCountedOnce(Runnable search) {
        Query query = mock(Query.class);
        when(query.getResultList()).thenReturn(List.of());
        when(query.getSingleResult()).thenReturn(0L);
        when(em.createQuery(anyString())).thenReturn(query);

        search.run();

        ArgumentCaptor<String> jpql = ArgumentCaptor.forClass(String.class);
        verify(em, times(2)).createQuery(jpql.capture());
        assertThat(jpql.getAllValues().get(0)).endsWith("order by order1.orderId desc");
        assertThat(jpql.getAllValues().get(1)).startsWith("select count(distinct order1)");
    }
}
