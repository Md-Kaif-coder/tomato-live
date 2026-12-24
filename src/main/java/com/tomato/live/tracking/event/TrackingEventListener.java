
package com.tomato.live.tracking.event;

import java.util.List;

import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import com.tomato.live.order.entity.Order;
import com.tomato.live.order.entity.OrderStatus;
import com.tomato.live.order.repository.OrderRepository;
import com.tomato.live.tracking.service.TrackingEmitterRegistry;
import com.tomato.live.tracking.service.TrackingSnapshotService;

@Component
public class TrackingEventListener {

    private final TrackingEmitterRegistry emitterRegistry;
    private final TrackingSnapshotService snapshotService;
    private final OrderRepository orderRepository;

    public TrackingEventListener(
            TrackingEmitterRegistry emitterRegistry,
            TrackingSnapshotService snapshotService,
            OrderRepository orderRepository) {

        this.emitterRegistry = emitterRegistry;
        this.snapshotService = snapshotService;
        this.orderRepository = orderRepository;
    }

    // Send status updates only after successful database commit.
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onOrderStatusChanged(OrderStatusChangedEvent event) {

        var snapshot = snapshotService.getSnapshotForOrder(
                event.orderId());

        emitterRegistry.send(
                event.orderId(),
                "status",
                snapshot);
    }

    // Send rider location updates to all assigned active orders.
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onRiderLocationUpdated(
            RiderLocationUpdatedEvent event) {

        List<Order> activeOrders =
                orderRepository.findByRiderIdAndStatusIn(
                        event.riderId(),
                        List.of(
                                OrderStatus.READY,
                                OrderStatus.PICKED_UP));

        for (Order order : activeOrders) {

            var snapshot = snapshotService.getSnapshotForOrder(
                    order.getId());

            emitterRegistry.send(
                    order.getId(),
                    "location",
                    snapshot);
        }
    }
}
