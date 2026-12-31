package com.omisys.delivery.server.domain.repository;

import com.omisys.delivery.server.domain.model.vo.DeliveryState;
import com.querydsl.jpa.JPQLTemplates;
import com.querydsl.jpa.impl.JPAQueryFactory;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import org.junit.jupiter.api.BeforeEach;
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
class DeliveryRepositoryImplTest {

    private static final PageRequest PAGE = PageRequest.of(0, 10, Sort.by("createdAt"));

    private final EntityManager em = mock(EntityManager.class, RETURNS_DEEP_STUBS);
    private final DeliveryRepositoryImpl repository =
            new DeliveryRepositoryImpl(new JPAQueryFactory(JPQLTemplates.DEFAULT, () -> em));

    @BeforeEach
    void setUp() {
        Query query = mock(Query.class);
        when(query.getResultList()).thenReturn(List.of());
        when(query.getSingleResult()).thenReturn(0L);
        when(em.createQuery(anyString())).thenReturn(query);
    }

    @Test
    @DisplayName("내 배송과 전체 배송은 배송 번호 내림차순이다")
    void newest_first() {
        repository.getMyDelivery(PAGE, 1L, null);
        repository.getAllDelivery(PAGE, null, null);

        ArgumentCaptor<String> jpql = ArgumentCaptor.forClass(String.class);
        verify(em, times(4)).createQuery(jpql.capture());
        assertThat(jpql.getAllValues()).filteredOn(q -> !q.contains("count("))
                .hasSize(2)
                .allSatisfy(q -> assertThat(q).endsWith("order by delivery.deliveryId desc"));
    }

    @Test
    @DisplayName("내 배송의 상태 필터는 목록과 전체 건수에 함께 걸린다")
    void my_delivery_filtered_by_state() {
        repository.getMyDelivery(PAGE, 1L, DeliveryState.SHIPPING);

        ArgumentCaptor<String> jpql = ArgumentCaptor.forClass(String.class);
        verify(em, times(2)).createQuery(jpql.capture());
        assertThat(jpql.getAllValues()).allSatisfy(q -> assertThat(q).contains("delivery.state = "));
    }
}
