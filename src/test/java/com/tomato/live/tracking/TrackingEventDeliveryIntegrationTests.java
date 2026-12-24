
package com.tomato.live.tracking;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import com.tomato.live.order.entity.Order;
import com.tomato.live.order.entity.OrderStatus;
import com.tomato.live.order.repository.OrderRepository;
import com.tomato.live.tracking.dto.TrackingSnapshotResponse;
import com.tomato.live.tracking.event.OrderStatusChangedEvent;
import com.tomato.live.tracking.event.RiderLocationUpdatedEvent;
import com.tomato.live.tracking.service.TrackingEmitterRegistry;
import com.tomato.live.tracking.service.TrackingSnapshotService;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest
class TrackingEventDeliveryIntegrationTests {

    @Autowired
    private ApplicationEventPublisher eventPublisher;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @MockitoBean
    private TrackingEmitterRegistry emitterRegistry;

    @MockitoBean
    private TrackingSnapshotService snapshotService;

    @MockitoBean
    private OrderRepository orderRepository;

    @Test
    void statusEventMustBeSentOnlyAfterTransactionCommits() {

        UUID orderId = UUID.randomUUID();

        TrackingSnapshotResponse snapshot =
                new TrackingSnapshotResponse(
                        orderId,
                        "READY",
                        null,
                        null,
                        null,
                        false,
                        null,
                        OffsetDateTime.now()
                );

        when(snapshotService.getSnapshotForOrder(orderId))
                .thenReturn(snapshot);

        TransactionTemplate transaction =
                new TransactionTemplate(transactionManager);

        transaction.executeWithoutResult(status -> {

            eventPublisher.publishEvent(
                    new OrderStatusChangedEvent(orderId));

            // Event must not be sent before commit.
            verifyNoInteractions(emitterRegistry);
        });

        // Event must be sent after successful commit.
        verify(snapshotService).getSnapshotForOrder(orderId);
        verify(emitterRegistry).send(
                orderId,
                "status",
                snapshot
        );
    }

    @Test
    void riderLocationEventMustReachAssignedActiveOrdersAfterCommit() {

        UUID riderId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();

        Order order = org.mockito.Mockito.mock(Order.class);
        when(order.getId()).thenReturn(orderId);

        TrackingSnapshotResponse snapshot =
                new TrackingSnapshotResponse(
                        orderId,
                        "PICKED_UP",
                        riderId,
                        28.60,
                        77.20,
                        true,
                        5,
                        OffsetDateTime.now()
                );

        when(orderRepository.findByRiderIdAndStatusIn(
                riderId,
                List.of(OrderStatus.READY, OrderStatus.PICKED_UP)))
                .thenReturn(List.of(order));

        when(snapshotService.getSnapshotForOrder(orderId))
                .thenReturn(snapshot);

        TransactionTemplate transaction =
                new TransactionTemplate(transactionManager);

        transaction.executeWithoutResult(status -> {

            eventPublisher.publishEvent(
                    new RiderLocationUpdatedEvent(riderId));

            // No location event before commit.
            verifyNoInteractions(emitterRegistry);
        });

        verify(orderRepository).findByRiderIdAndStatusIn(
                riderId,
                List.of(OrderStatus.READY, OrderStatus.PICKED_UP)
        );

        verify(snapshotService).getSnapshotForOrder(orderId);

        verify(emitterRegistry).send(
                orderId,
                "location",
                snapshot
        );
    }
}
