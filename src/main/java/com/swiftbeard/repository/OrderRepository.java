package com.swiftbeard.repository;

import com.swiftbeard.domain.Order;
import java.util.Optional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.*;
import org.springframework.stereotype.Repository;

/**
 * Spring Data JPA repository for the Order entity.
 */
@SuppressWarnings("unused")
@Repository
public interface OrderRepository extends JpaRepository<Order, Long> {
    @EntityGraph(attributePaths = { "items", "items.product" })
    Optional<Order> findOneWithItemsById(Long id);

    @EntityGraph(attributePaths = { "items", "items.product" })
    Optional<Order> findOneWithItemsByIdAndUserId(Long id, Long userId);

    @EntityGraph(attributePaths = { "items", "items.product" })
    Page<Order> findAllByUserIdOrderByOrderDateDesc(Long userId, Pageable pageable);

    Optional<Order> findByOrderNumber(String orderNumber);
}
