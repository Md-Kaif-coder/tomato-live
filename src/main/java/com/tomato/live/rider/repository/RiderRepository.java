
package com.tomato.live.rider.repository;

import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

import com.tomato.live.rider.entity.Rider;

public interface RiderRepository extends JpaRepository<Rider, UUID> {
}
