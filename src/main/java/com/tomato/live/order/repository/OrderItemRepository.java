
package com.tomato.live.order.repository;

import java.util.List;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

import com.tomato.live.order.entity.OrderItem;
import java.util.Collection;
import java.util.List;

import com.tomato.live.order.entity.OrderStatus;

public interface OrderItemRepository extends JpaRepository<OrderItem, UUID> {


    List<OrderItem> findByOrderId(UUID orderId);

}
