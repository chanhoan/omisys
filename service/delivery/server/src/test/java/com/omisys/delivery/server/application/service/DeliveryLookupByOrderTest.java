package com.omisys.delivery.server.application.service;

import com.omisys.delivery.server.domain.model.Delivery;
import com.omisys.delivery.server.domain.repository.DeliveryRepository;
import com.omisys.delivery.server.exception.DeliveryErrorCode;
import com.omisys.delivery.server.exception.DeliveryException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class DeliveryLookupByOrderTest {

    private final DeliveryRepository repository = mock(DeliveryRepository.class);
    private final DeliveryService service = new DeliveryService(repository, null, null, null);

    @Test
    @DisplayName("주문 ID로 본인의 배송만 조회한다")
    void only_owner_can_look_up_by_order() {
        when(repository.findByOrderId(20L)).thenReturn(Optional.of(Delivery.create(20L, 1L)));

        assertThat(service.getMyDeliveryByOrder(1L, 20L).orderId()).isEqualTo(20L);
        assertThatThrownBy(() -> service.getMyDeliveryByOrder(2L, 20L))
                .isInstanceOfSatisfying(DeliveryException.class, e -> assertThat(e.getErrorCode())
                        .isEqualTo(DeliveryErrorCode.DELIVERY_PERMISSION_DENIED));
    }

    @Test
    @DisplayName("배송이 아직 없는 주문은 404다")
    void no_delivery_yet() {
        when(repository.findByOrderId(21L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.getMyDeliveryByOrder(1L, 21L))
                .isInstanceOfSatisfying(DeliveryException.class, e -> assertThat(e.getErrorCode())
                        .isEqualTo(DeliveryErrorCode.DELIVERY_NOT_FOUND));
    }
}
