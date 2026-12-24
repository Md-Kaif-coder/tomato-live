
package com.tomato.live.order.repository;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.tomato.live.order.entity.Order;
import com.tomato.live.order.entity.OrderStatus;

public interface OrderRepository extends JpaRepository<Order, UUID> {

    // PLACED -> ACCEPTED
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = """
            UPDATE orders
            SET status = 'ACCEPTED',
                version = version + 1,
                updated_at = NOW()
            WHERE id = :orderId
              AND restaurant_id = :restaurantId
              AND status = 'PLACED'
              AND payment_status = 'PAID'
            """, nativeQuery = true)
    int acceptPaidOrder(
            @Param("orderId") UUID orderId,
            @Param("restaurantId") UUID restaurantId);

    // ACCEPTED -> READY
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = """
            UPDATE orders
            SET status = 'READY',
                ready_at = NOW(),
                version = version + 1,
                updated_at = NOW()
            WHERE id = :orderId
              AND restaurant_id = :restaurantId
              AND status = 'ACCEPTED'
              AND payment_status = 'PAID'
            """, nativeQuery = true)
    int markOrderReady(
            @Param("orderId") UUID orderId,
            @Param("restaurantId") UUID restaurantId);

    // READY -> PICKED_UP
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = """
            UPDATE orders
            SET status = 'PICKED_UP',
                picked_up_at = NOW(),
                version = version + 1,
                updated_at = NOW()
            WHERE id = :orderId
              AND rider_id = :riderId
              AND status = 'READY'
            """, nativeQuery = true)
    int markOrderPickedUp(
            @Param("orderId") UUID orderId,
            @Param("riderId") UUID riderId);

    // PICKED_UP -> DELIVERED
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = """
            UPDATE orders
            SET status = 'DELIVERED',
                delivered_at = NOW(),
                version = version + 1,
                updated_at = NOW()
            WHERE id = :orderId
              AND rider_id = :riderId
              AND status = 'PICKED_UP'
            """, nativeQuery = true)
    int markOrderDelivered(
            @Param("orderId") UUID orderId,
            @Param("riderId") UUID riderId);

    // PLACED -> CANCELLED
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = """
            UPDATE orders
            SET status = 'CANCELLED',
                version = version + 1,
                updated_at = NOW()
            WHERE id = :orderId
              AND customer_id = :customerId
              AND status = 'PLACED'
              AND payment_status = 'PENDING'
            """, nativeQuery = true)
    int cancelPlacedOrder(
            @Param("orderId") UUID orderId,
            @Param("customerId") UUID customerId);

    // Find active orders assigned to a rider for live tracking.
    List<Order> findByRiderIdAndStatusIn(
            UUID riderId,
            Collection<OrderStatus> statuses);
}
