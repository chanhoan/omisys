package com.omisys.order.server.infrastructure.messaging;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.omisys.common.domain.entity.KafkaTopicConstant;
import com.omisys.order.order_dto.dto.PreOrderReservationDto;
import com.omisys.order.server.application.service.OrderCreateService;
import com.omisys.order.server.application.service.PreOrderSlotService;
import com.omisys.order.server.domain.model.PreOrderReservation;
import com.omisys.order.server.domain.repository.PreOrderReservationRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional
@Slf4j(topic = "PreOrderConsumer")
public class PreOrderConsumer {

    public final OrderCreateService orderCreateService;
    private final ObjectMapper objectMapper;
    private final PreOrderReservationRepository reservationRepository;
    private final PreOrderSlotService preOrderSlotService;

    // Outbox가 미리 직렬화한 JSON 문자열을 JsonSerializer가 다시 감싸 보내므로 String으로 받아 직접 파싱한다
    @KafkaListener(topics = KafkaTopicConstant.PROCESS_PREORDER, groupId = "product",
            concurrency = "" + KafkaTopicConstant.PREORDER_PARTITIONS)
    public void consume(
            @Payload String payload,
            @Header(name = "kafka_receivedMessageKey") String userId) throws JsonProcessingException {

        PreOrderMessage message = PreOrderMessage.parse(objectMapper, payload);
        long parsedUserId = Long.parseLong(userId);
        String productId = message.productId();
        PreOrderReservationDto reservation = message.reservation();
        // 주문이 취소됐거나 슬롯을 이미 돌려준 예약이 다시 오면 슬롯 없는 주문이 생기므로 예약 번호로 먼저 거른다
        if (reservation != null && reservationRepository.existsById(reservation.reservationId())) {
            log.warn("이미 처리된 사전예약 이벤트: {}", reservation);
            return;
        }
        // Outbox는 최소 1회 전달이라 같은 이벤트가 다시 올 수 있다. 사전예약은 사용자당 상품 1건이므로 취소되지 않은 주문이 있으면 건너뛴다.
        // 같은 사용자의 메시지는 key(userId)가 같아 한 파티션에서 순서대로 처리되므로 확인-생성 사이 경쟁이 없다.
        // 파티션 수를 늘리는 순간에는 예전 파티션에 남은 메시지와 겹칠 수 있는데, 같은 예약은 아래의 예약 번호 기본키가 막는다
        if (preOrderSlotService.hasLivePreOrder(parsedUserId, productId)) {
            log.warn("duplicate preorder event skipped: userId={} productId={}", userId, productId);
            return;
        }
        log.info("preorder by {}", userId);
        if (reservation == null) {
            orderCreateService.createOrder(parsedUserId, message.order());
        } else {
            // 원격 호출 전에 기록해 같은 예약을 동시에 처리하는 다른 쪽을 기본키로 막는다
            PreOrderReservation record = reservationRepository.saveAndFlush(new PreOrderReservation(
                    reservation.reservationId(), reservation.preOrderId(), parsedUserId));
            record.setOrderId(orderCreateService.createOrder(parsedUserId, message.order()).orderId());
        }
        log.info("process preorder : {}", productId);
    }

}
