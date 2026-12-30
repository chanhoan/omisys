package com.omisys.product.infrastructure.utils;

public class RedisUtils {

    public static String getRedisKeyOfPreOrder(long preOrderId) {
        return "preorder.request.%s".formatted(preOrderId);
    }

    public static String getRedisKeyOfReservation(long preOrderId) {
        return "preorder.reservation.%s".formatted(preOrderId);
    }

}
