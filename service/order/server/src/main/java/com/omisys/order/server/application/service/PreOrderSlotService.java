package com.omisys.order.server.application.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.omisys.common.domain.entity.KafkaTopicConstant;
import com.omisys.order.order_dto.dto.PreOrderReservationDto;
import com.omisys.order.server.domain.model.Order;
import com.omisys.order.server.domain.model.PreOrderReservation;
import com.omisys.order.server.domain.model.outbox.OutboxEvent;
import com.omisys.order.server.domain.model.vo.OrderState;
import com.omisys.order.server.domain.model.vo.OrderType;
import com.omisys.order.server.domain.repository.OrderRepository;
import com.omisys.order.server.domain.repository.PreOrderReservationRepository;
import com.omisys.order.server.infrastructure.repository.OutboxEventRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 상품 서비스가 Redis에 잡아 둔 사전예약 슬롯을 돌려준다. */
@Service
@Slf4j(topic = "PreOrderSlotService")
@RequiredArgsConstructor
public class PreOrderSlotService {

    private final OrderRepository orderRepository;
    private final PreOrderReservationRepository reservationRepository;
    private final OutboxEventRepository outboxEventRepository;
    private final ObjectMapper objectMapper;

    /** 주문을 취소하는 트랜잭션에서 호출한다. 주문은 한 번만 취소되므로 반환도 한 번만 저장된다. */
    @Transactional
    public void releaseByCanceledOrder(Order order) {
        if (order.getType() == OrderType.PREORDER) {
            reservationRepository.findByOrderId(order.getOrderId()).ifPresent(this::saveReleaseEvent);
        }
    }

    /** 재시도를 다 쓰고도 주문을 만들지 못한 예약을 끝낸다. 기록이 남아 뒤늦게 다시 온 같은 예약은 주문이 되지 않는다. */
    @Transactional
    public void releaseFailedReservation(PreOrderReservationDto failed, String productId) {
        if (reservationRepository.existsById(failed.reservationId())) {
            log.info("이미 처리된 사전예약: {}", failed);
            return;
        }
        if (hasLivePreOrder(failed.userId(), productId)) {
            log.warn("유효한 사전예약 주문이 있어 슬롯을 돌려주지 않는다: {}", failed);
            return;
        }
        saveReleaseEvent(reservationRepository.saveAndFlush(new PreOrderReservation(
                failed.reservationId(), failed.preOrderId(), failed.userId())));
    }

    public boolean hasLivePreOrder(Long userId, String productId) {
        return orderRepository.existsByUserIdAndTypeAndStateNotAndOrderProducts_ProductId(
                userId, OrderType.PREORDER, OrderState.CANCELED, productId);
    }

    private void saveReleaseEvent(PreOrderReservation reservation) {
        String payload;
        try {
            payload = objectMapper.writeValueAsString(new PreOrderReservationDto(
                    reservation.getReservationId(), reservation.getPreOrderId(), reservation.getUserId()));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("사전예약 슬롯 반환 payload 직렬화 실패", e);
        }
        outboxEventRepository.save(OutboxEvent.pending(
                "PREORDER", reservation.getReservationId(),
                KafkaTopicConstant.ERROR_IN_PROCESS_PREORDER,
                String.valueOf(reservation.getUserId()),
                payload));
    }
}
