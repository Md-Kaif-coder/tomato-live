
package com.tomato.live.rider.entity;

import java.time.OffsetDateTime;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "riders")
public class Rider {

    @Id
    private UUID id;

    @Column(nullable = false)
    private int capacity;

    @Column(name = "active_orders", nullable = false)
    private int activeOrders;

    @Column(name = "reserved_orders", nullable = false)
    private int reservedOrders;

    @Column(name = "is_available", nullable = false)
    private boolean isAvailable;

    @Column(name = "last_location_at")
    private OffsetDateTime lastLocationAt;

    private Double lat;

    private Double lng;

    protected Rider() {
    }

    public Rider(UUID id, int capacity) {
        this(id, capacity, null, null);
    }

    public Rider(UUID id, int capacity, Double lat, Double lng) {
        this.id = id;
        this.capacity = capacity;
        this.activeOrders = 0;
        this.reservedOrders = 0;
        this.isAvailable = true;
        this.lat = lat;
        this.lng = lng;

        if (lat != null && lng != null) {
            this.lastLocationAt = OffsetDateTime.now();
        }
    }

    public UUID getId() {
        return id;
    }

    public int getCapacity() {
        return capacity;
    }

    public int getActiveOrders() {
        return activeOrders;
    }

    public int getReservedOrders() {
        return reservedOrders;
    }

    public boolean isAvailable() {
        return isAvailable;
    }

    public OffsetDateTime getLastLocationAt() {
        return lastLocationAt;
    }

    public Double getLat() {
        return lat;
    }

    public Double getLng() {
        return lng;
    }
}
