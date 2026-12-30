package com.omisys.order.server.application.service;

import com.omisys.order.server.domain.repository.OrderRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.Pageable;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDateTime;
import java.util.List;
import java.util.stream.LongStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.*;

class UnpaidOrderExpirationSchedulerTest {

    private final OrderRepository orderRepository = mock(OrderRepository.class);
    private final OrderService orderService = mock(OrderService.class);
    private final UnpaidOrderExpirationScheduler scheduler =
            new UnpaidOrderExpirationScheduler(orderRepository, orderService);

    private List<Long> unpaid = LongStream.rangeClosed(1, 5).boxed().toList();

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(scheduler, "expirationMinutes", 30L);
        ReflectionTestUtils.setField(scheduler, "maxPerRun", 2);
        when(orderRepository.findUnpaidOrderIds(any(), anyLong(), any())).thenAnswer(inv -> unpaid.stream()
                .filter(id -> id > inv.<Long>getArgument(1))
                .limit(inv.<Pageable>getArgument(2).getPageSize())
                .toList());
    }

    @Test
    @DisplayName("30분이 지난 주문만, 한 번에 상한만큼만 처리한다")
    void run_respectsCutoffAndCap() {
        scheduler.expireUnpaidOrders();

        ArgumentCaptor<LocalDateTime> cutoff = ArgumentCaptor.forClass(LocalDateTime.class);
        verify(orderRepository).findUnpaidOrderIds(cutoff.capture(), anyLong(), any());
        assertThat(cutoff.getValue()).isCloseTo(LocalDateTime.now().minusMinutes(30),
                within(10, java.time.temporal.ChronoUnit.SECONDS));
        verify(orderService, times(2)).expireUnpaidOrder(anyLong());
    }

    @Test
    @DisplayName("한 주문이 실패해도 나머지를 계속 처리한다")
    void run_oneFailure_doesNotStopRest() {
        doThrow(new IllegalStateException("fail")).when(orderService).expireUnpaidOrder(1L);

        scheduler.expireUnpaidOrders();

        verify(orderService).expireUnpaidOrder(2L);
    }

    @Test
    @DisplayName("상한만큼의 앞쪽 주문이 계속 실패해도 뒤 주문까지 도달하고, 끝나면 처음부터 다시 시도한다")
    void run_failingHead_doesNotStarveRest() {
        doThrow(new IllegalStateException("fail")).when(orderService).expireUnpaidOrder(1L);
        doThrow(new IllegalStateException("fail")).when(orderService).expireUnpaidOrder(2L);

        scheduler.expireUnpaidOrders();
        scheduler.expireUnpaidOrders();
        scheduler.expireUnpaidOrders();

        for (long id = 1; id <= 5; id++) {
            verify(orderService).expireUnpaidOrder(id);
        }

        scheduler.expireUnpaidOrders();
        verify(orderService, times(2)).expireUnpaidOrder(1L);
    }
}
