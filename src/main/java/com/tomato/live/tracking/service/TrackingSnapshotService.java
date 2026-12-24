
package com.tomato.live.tracking.service;

import java.time.OffsetDateTime;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.tomato.live.order.entity.Order;
import com.tomato.live.order.repository.OrderRepository;
import com.tomato.live.order.service.OrderDetailsService;
import com.tomato.live.rider.entity.Rider;
import com.tomato.live.rider.repository.RiderRepository;
import com.tomato.live.rider.service.RiderLocationService;
import com.tomato.live.tracking.dto.TrackingSnapshotResponse;
import com.tomato.live.user.entity.UserRole;

@Service
public class TrackingSnapshotService {

    private static final long OFFLINE_THRESHOLD_SECONDS = 60;
    private static final double AVERAGE_SPEED_KMH = 20.0;

    private final OrderRepository orderRepository;
    private final RiderRepository riderRepository;
    private final RiderLocationService riderLocationService;
    private final OrderDetailsService orderDetailsService;

    public TrackingSnapshotService(
            OrderRepository orderRepository,
            RiderRepository riderRepository,
            RiderLocationService riderLocationService,
            OrderDetailsService orderDetailsService) {
        this.orderRepository = orderRepository;
        this.riderRepository = riderRepository;
        this.riderLocationService = riderLocationService;
        this.orderDetailsService = orderDetailsService;
    }

    @Transactional(readOnly = true)
    public TrackingSnapshotResponse getSnapshot(
            UUID orderId,
            UUID actorId,
            UserRole role) {

        orderDetailsService.getOrder(orderId, actorId, role);
        return buildSnapshot(orderId);
    }

    @Transactional(readOnly = true)
    public TrackingSnapshotResponse getSnapshotForOrder(UUID orderId) {
        return buildSnapshot(orderId);
    }

    private TrackingSnapshotResponse buildSnapshot(UUID orderId) {
        Order order = orderRepository.findById(orderId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND, "Order not found"));

        UUID riderId = order.getRiderId();
        OffsetDateTime now = OffsetDateTime.now();

        if (riderId == null) {
            return new TrackingSnapshotResponse(
                    order.getId(), order.getStatus().name(),
                    null, null, null, false, null, now);
        }

        Rider rider = riderRepository.findById(riderId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND, "Assigned rider not found"));

        OffsetDateTime lastLocationAt = rider.getLastLocationAt();

        boolean locationFresh = lastLocationAt != null
                && !lastLocationAt.isAfter(now)
                && !lastLocationAt.isBefore(
                        now.minusSeconds(OFFLINE_THRESHOLD_SECONDS));

        boolean riderOnline = locationFresh
                && riderLocationService.isRiderOnline(riderId);

        if (!riderOnline
        || rider.getLat() == null
        || rider.getLng() == null) {

            return new TrackingSnapshotResponse(
                    order.getId(), order.getStatus().name(),
                    riderId, null, null, false, null, now);
        }

        int etaMinutes = calculateEtaMinutes(
                rider.getLat(), rider.getLng(),
                order.getDeliveryLat(), order.getDeliveryLng());

        return new TrackingSnapshotResponse(
                order.getId(), order.getStatus().name(),
                riderId, rider.getLat(), rider.getLng(),
                true, etaMinutes, now);
    }

    private int calculateEtaMinutes(
            double riderLat, double riderLng,
            double deliveryLat, double deliveryLng) {

        double distanceKm = haversineDistanceKm(
                riderLat, riderLng, deliveryLat, deliveryLng);

        return (int) Math.ceil(
                (distanceKm / AVERAGE_SPEED_KMH) * 60.0);
    }

    private double haversineDistanceKm(
            double lat1, double lng1,
            double lat2, double lng2) {

        double earthRadiusKm = 6371.0;
        double latDistance = Math.toRadians(lat2 - lat1);
        double lngDistance = Math.toRadians(lng2 - lng1);

        double a = Math.sin(latDistance / 2)
                * Math.sin(latDistance / 2)
                + Math.cos(Math.toRadians(lat1))
                * Math.cos(Math.toRadians(lat2))
                * Math.sin(lngDistance / 2)
                * Math.sin(lngDistance / 2);

        double centralAngle = 2 * Math.atan2(
                Math.sqrt(a), Math.sqrt(1 - a));

        return earthRadiusKm * centralAngle;
    }
}
