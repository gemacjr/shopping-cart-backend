package com.swiftbeard.repository;

import com.swiftbeard.domain.Cart;
import com.swiftbeard.domain.enumeration.CartStatus;
import java.util.Optional;
import org.springframework.data.jpa.repository.*;
import org.springframework.stereotype.Repository;

/**
 * Spring Data JPA repository for the Cart entity.
 */
@SuppressWarnings("unused")
@Repository
public interface CartRepository extends JpaRepository<Cart, Long> {
    @EntityGraph(attributePaths = { "items", "items.product" })
    Optional<Cart> findOneWithItemsById(Long id);

    @EntityGraph(attributePaths = { "items", "items.product" })
    Optional<Cart> findOneWithItemsByUserIdAndStatus(Long userId, CartStatus status);

    @EntityGraph(attributePaths = { "items", "items.product" })
    Optional<Cart> findOneWithItemsBySessionIdAndStatus(String sessionId, CartStatus status);

    Optional<Cart> findOneByUserIdAndStatus(Long userId, CartStatus status);
}
