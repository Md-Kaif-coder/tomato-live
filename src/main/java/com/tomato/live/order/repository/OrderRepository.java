
package com.tomato.live.order.repository;

import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

import com.tomato.live.order.entity.Order;

public interface OrderRepository extends JpaRepository<Order, UUID> {
}
