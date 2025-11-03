package com.swiftbeard.service;

import com.swiftbeard.domain.Cart;
import com.swiftbeard.domain.CartItem;
import com.swiftbeard.domain.Product;
import com.swiftbeard.domain.enumeration.CartStatus;
import com.swiftbeard.repository.CartItemRepository;
import com.swiftbeard.repository.CartRepository;
import com.swiftbeard.repository.ProductRepository;
import com.swiftbeard.service.dto.CartDTO;
import com.swiftbeard.service.dto.CartItemDTO;
import com.swiftbeard.service.dto.ProductSummaryDTO;
import com.swiftbeard.service.exception.InsufficientStockException;
import com.swiftbeard.service.exception.InvalidCartOperationException;
import com.swiftbeard.service.exception.ResourceNotFoundException;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Service encapsulating the shopping cart business logic.
 */
@Service
@Transactional
public class CartService {

    private static final Logger LOG = LoggerFactory.getLogger(CartService.class);
    private static final BigDecimal ZERO_MONEY = BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);

    private final CartRepository cartRepository;
    private final CartItemRepository cartItemRepository;
    private final ProductRepository productRepository;

    public CartService(CartRepository cartRepository, CartItemRepository cartItemRepository, ProductRepository productRepository) {
        this.cartRepository = cartRepository;
        this.cartItemRepository = cartItemRepository;
        this.productRepository = productRepository;
    }

    public CartDTO addItemToCart(Long userId, Long productId, Integer quantity) {
        LOG.debug("Adding product {} (quantity={}) to cart for user {}", productId, quantity, userId);
        validateQuantity(quantity);

        Product product = getProductOrThrow(productId);
        validateProductAvailability(product);
        Cart cart = getOrCreateActiveCartForUser(userId);

        CartItem cartItem = cartItemRepository.findByCartIdAndProductId(cart.getId(), product.getId()).orElse(null);
        if (cartItem == null) {
            cartItem = buildNewCartItem(cart, product);
        }

        int targetQuantity = cartItem.getQuantity() + quantity;
        applyQuantityToItem(cartItem, targetQuantity, product);

        cart.setLastModifiedDate(Instant.now());
        cartItemRepository.save(cartItem);
        cartRepository.save(cart);

        return toCartDto(loadCartWithItems(cart.getId()));
    }

    public CartDTO removeItemFromCart(Long userId, Long cartItemId) {
        LOG.debug("Removing cart item {} for user {}", cartItemId, userId);
        Cart cart = getActiveCartForUpdate(userId);
        CartItem cartItem = cartItemRepository
            .findByIdAndCartId(cartItemId, cart.getId())
            .orElseThrow(() -> new ResourceNotFoundException("Cart item not found: " + cartItemId));

        assertOwnership(cartItem, userId);

        cart.removeItems(cartItem);
        cartItemRepository.delete(cartItem);

        cart.setLastModifiedDate(Instant.now());
        cartRepository.save(cart);

        return toCartDto(loadCartWithItems(cart.getId()));
    }

    public CartDTO updateCartItemQuantity(Long userId, Long cartItemId, Integer newQuantity) {
        LOG.debug("Updating quantity for cart item {} (user {}), new quantity {}", cartItemId, userId, newQuantity);
        Objects.requireNonNull(newQuantity, "newQuantity must not be null");

        Cart cart = getActiveCartForUpdate(userId);
        CartItem cartItem = cartItemRepository
            .findByIdAndCartId(cartItemId, cart.getId())
            .orElseThrow(() -> new ResourceNotFoundException("Cart item not found: " + cartItemId));
        assertOwnership(cartItem, userId);

        if (newQuantity <= 0) {
            cart.removeItems(cartItem);
            cartItemRepository.delete(cartItem);
        } else {
            Product product = resolveProduct(cartItem.getProduct(), cartItem.getId());
            validateProductAvailability(product);
            applyQuantityToItem(cartItem, newQuantity, product);
            cartItemRepository.save(cartItem);
        }

        cart.setLastModifiedDate(Instant.now());
        cartRepository.save(cart);

        return toCartDto(loadCartWithItems(cart.getId()));
    }

    @Transactional(readOnly = true)
    public CartDTO getActiveCart(Long userId) {
        Optional<Cart> cart = cartRepository.findOneWithItemsByUserIdAndStatus(userId, CartStatus.ACTIVE);
        return cart.map(this::toCartDto).orElseGet(() -> emptyCartDto(userId));
    }

    public CartDTO clearCart(Long userId) {
        LOG.debug("Clearing active cart for user {}", userId);
        Optional<Cart> cartOpt = cartRepository.findOneWithItemsByUserIdAndStatus(userId, CartStatus.ACTIVE);
        if (cartOpt.isEmpty()) {
            return emptyCartDto(userId);
        }
        Cart cart = cartOpt.get();
        if (!cart.getItems().isEmpty()) {
            cartItemRepository.deleteByCartId(cart.getId());
            cart.getItems().clear();
        }
        cart.setLastModifiedDate(Instant.now());
        cartRepository.save(cart);

        return toCartDto(loadCartWithItems(cart.getId()));
    }

    public CartDTO mergeGuestCart(String sessionId, Long userId) {
        LOG.debug("Merging guest cart (session {}) into user {}", sessionId, userId);
        if (sessionId == null || sessionId.isBlank()) {
            throw new InvalidCartOperationException("Session id must be provided for guest cart merge");
        }

        Cart userCart = getOrCreateActiveCartForUser(userId);
        Optional<Cart> guestCartOpt = cartRepository.findOneWithItemsBySessionIdAndStatus(sessionId, CartStatus.ACTIVE);
        if (guestCartOpt.isEmpty()) {
            LOG.debug("No guest cart found for session {}, returning user cart", sessionId);
            return toCartDto(loadCartWithItems(userCart.getId()));
        }

        Cart guestCart = guestCartOpt.get();
        if (Objects.equals(userCart.getId(), guestCart.getId())) {
            userCart.setSessionId(null);
            cartRepository.save(userCart);
            return toCartDto(loadCartWithItems(userCart.getId()));
        }

        List<CartItem> guestItems = new ArrayList<>(guestCart.getItems());
        for (CartItem guestItem : guestItems) {
            Product product = resolveProduct(guestItem.getProduct(), guestItem.getId());
            validateProductAvailability(product);

            CartItem existing = cartItemRepository.findByCartIdAndProductId(userCart.getId(), product.getId()).orElse(null);
            int targetQuantity = guestItem.getQuantity() + (existing != null ? existing.getQuantity() : 0);

            if (existing == null) {
                CartItem freshItem = buildNewCartItem(userCart, product);
                applyQuantityToItem(freshItem, targetQuantity, product);
                cartItemRepository.save(freshItem);
            } else {
                applyQuantityToItem(existing, targetQuantity, product);
                cartItemRepository.save(existing);
            }
        }

        clearCartInternal(guestCart);
        guestCart.setStatus(CartStatus.CONVERTED);
        guestCart.setLastModifiedDate(Instant.now());
        guestCart.setSessionId(null);
        cartRepository.save(guestCart);

        userCart.setLastModifiedDate(Instant.now());
        cartRepository.save(userCart);

        return toCartDto(loadCartWithItems(userCart.getId()));
    }

    private Cart getOrCreateActiveCartForUser(Long userId) {
        Optional<Cart> existingCart = cartRepository.findOneWithItemsByUserIdAndStatus(userId, CartStatus.ACTIVE);
        if (existingCart.isPresent()) {
            return existingCart.get();
        }

        Instant now = Instant.now();
        Cart cart = new Cart();
        cart.setUserId(userId);
        cart.setStatus(CartStatus.ACTIVE);
        cart.setCreatedDate(now);
        cart.setLastModifiedDate(now);
        cart.setItems(new HashSet<>());
        Cart saved = cartRepository.save(cart);
        cartRepository.flush();
        return cartRepository.findOneWithItemsById(saved.getId()).orElse(saved);
    }

    private Cart getActiveCartForUpdate(Long userId) {
        return cartRepository
            .findOneWithItemsByUserIdAndStatus(userId, CartStatus.ACTIVE)
            .orElseThrow(() -> new ResourceNotFoundException("Active cart not found for user " + userId));
    }

    private Product getProductOrThrow(Long productId) {
        return productRepository.findById(productId).orElseThrow(() -> new ResourceNotFoundException("Product not found: " + productId));
    }

    private void validateProductAvailability(Product product) {
        if (Boolean.FALSE.equals(product.getIsActive())) {
            throw new InvalidCartOperationException("Product is not available for purchase: " + product.getSku());
        }
        if (product.getStockQuantity() == null || product.getStockQuantity() <= 0) {
            throw new InsufficientStockException("Product is out of stock: " + product.getSku());
        }
    }

    private void validateQuantity(Integer quantity) {
        if (quantity == null || quantity <= 0) {
            throw new InvalidCartOperationException("Quantity must be greater than zero");
        }
    }

    private void applyQuantityToItem(CartItem cartItem, int quantity, Product product) {
        if (quantity <= 0) {
            throw new InvalidCartOperationException("Quantity must be greater than zero");
        }
        if (product.getStockQuantity() < quantity) {
            throw new InsufficientStockException(
                "Requested quantity " + quantity + " exceeds available stock " + product.getStockQuantity()
            );
        }

        cartItem.setProduct(product);
        cartItem.setQuantity(quantity);
        cartItem.setUnitPrice(product.getPrice());
        cartItem.setTotalPrice(calculateLineTotal(product.getPrice(), quantity));
        if (cartItem.getAddedDate() == null) {
            cartItem.setAddedDate(Instant.now());
        }
    }

    private CartItem buildNewCartItem(@NotNull Cart cart, @NotNull Product product) {
        CartItem cartItem = new CartItem();
        cartItem.setCart(cart);
        cartItem.setProduct(product);
        cartItem.setQuantity(0);
        cartItem.setUnitPrice(product.getPrice());
        cartItem.setTotalPrice(ZERO_MONEY);
        cart.addItems(cartItem);
        return cartItem;
    }

    private BigDecimal calculateLineTotal(BigDecimal unitPrice, int quantity) {
        BigDecimal price = unitPrice == null ? BigDecimal.ZERO : unitPrice;
        return price.multiply(BigDecimal.valueOf(quantity)).setScale(2, RoundingMode.HALF_UP);
    }

    private void assertOwnership(CartItem cartItem, Long userId) {
        Cart ownerCart = cartItem.getCart();
        if (ownerCart == null || !Objects.equals(ownerCart.getUserId(), userId)) {
            throw new InvalidCartOperationException("Cart item does not belong to user " + userId);
        }
    }

    private void clearCartInternal(Cart cart) {
        if (cart.getId() != null) {
            cartItemRepository.deleteByCartId(cart.getId());
        }
        Set<CartItem> currentItems = cart.getItems();
        if (currentItems != null) {
            currentItems.clear();
        }
    }

    private Cart loadCartWithItems(Long cartId) {
        return cartRepository
            .findOneWithItemsById(cartId)
            .orElseThrow(() -> new ResourceNotFoundException("Cart not found with id " + cartId));
    }

    private CartDTO toCartDto(Cart cart) {
        CartDTO dto = new CartDTO();
        dto.setId(cart.getId());
        dto.setUserId(cart.getUserId());
        dto.setStatus(cart.getStatus());
        dto.setCreatedDate(cart.getCreatedDate());
        dto.setLastModifiedDate(cart.getLastModifiedDate());
        dto.setSessionId(cart.getSessionId());

        BigDecimal totalAmount = ZERO_MONEY;
        int totalQuantity = 0;

        for (CartItem item : safeItems(cart.getItems())) {
            CartItemDTO itemDTO = new CartItemDTO();
            itemDTO.setId(item.getId());
            itemDTO.setQuantity(item.getQuantity());
            itemDTO.setUnitPrice(item.getUnitPrice());
            itemDTO.setTotalPrice(item.getTotalPrice());
            itemDTO.setAddedDate(item.getAddedDate());

            Product product = item.getProduct();
            if (product != null) {
                ProductSummaryDTO productDTO = new ProductSummaryDTO();
                productDTO.setId(product.getId());
                productDTO.setName(product.getName());
                productDTO.setSku(product.getSku());
                productDTO.setPrice(product.getPrice());
                productDTO.setImageUrl(product.getImageUrl());
                productDTO.setActive(product.getIsActive());
                productDTO.setStockQuantity(product.getStockQuantity());
                productDTO.setCategory(product.getCategory());
                itemDTO.setProduct(productDTO);
            }

            dto.getItems().add(itemDTO);
            if (itemDTO.getTotalPrice() != null) {
                totalAmount = totalAmount.add(itemDTO.getTotalPrice());
            }
            if (itemDTO.getQuantity() != null) {
                totalQuantity += itemDTO.getQuantity();
            }
        }

        dto.setTotalAmount(totalAmount.setScale(2, RoundingMode.HALF_UP));
        dto.setTotalQuantity(totalQuantity);
        return dto;
    }

    private List<CartItem> safeItems(Set<CartItem> items) {
        return items == null ? List.of() : new ArrayList<>(items);
    }

    private CartDTO emptyCartDto(Long userId) {
        CartDTO dto = new CartDTO();
        dto.setUserId(userId);
        dto.setStatus(CartStatus.ACTIVE);
        dto.setTotalAmount(ZERO_MONEY);
        dto.setTotalQuantity(0);
        return dto;
    }

    private Product resolveProduct(Product reference, Long cartItemId) {
        if (reference != null && reference.getId() != null) {
            if (reference.getName() != null) {
                return reference;
            }
            return productRepository
                .findById(reference.getId())
                .orElseThrow(() -> new ResourceNotFoundException("Product not found: " + reference.getId()));
        }
        throw new ResourceNotFoundException("Product reference missing for cart item " + cartItemId);
    }
}
