package com.tomato.live.tracking.event;

import java.util.UUID;

public record RiderLocationUpdatedEvent(UUID riderId) {}