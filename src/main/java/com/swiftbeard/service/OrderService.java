package com.swiftbeard.service;

import com.swiftbeard.domain.Cart;
import com.swiftbeard.domain.CartItem;
import com.swiftbeard.domain.Order;
import com.swiftbeard.domain.OrderItem;
import com.swiftbeard.domain.Product;
import com.swiftbeard.domain.enumeration.CartStatus;
import com.swiftbeard.domain.enumeration.OrderStatus;
import com.swiftbeard.repository.CartItemRepository;
import com.swiftbeard.repository.CartRepository;
import com.swiftbeard.repository.OrderItemRepository;
import com.swiftbeard.repository.OrderRepository;
import com.swiftbeard.repository.ProductRepository;
import com.swiftbeard.service.dto.CheckoutRequestDTO;
import com.swiftbeard.service.dto.OrderDTO;
import com.swiftbeard.service.dto.OrderItemDTO;
import com.swiftbeard.service.dto.ProductSummaryDTO;
import com.swiftbeard.service.dto.ShippingAddressDTO;
import com.swiftbeard.service.exception.InsufficientStockException;
import com.swiftbeard.service.exception.InvalidCartOperationException;
import com.swiftbeard.service.exception.InvalidOrderOperationException;
import com.swiftbeard.service.exception.ResourceNotFoundException;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Checkout and order management business logic.
 */
@Service
@Transactional
public class OrderService {

    private static final Logger LOG = LoggerFactory.getLogger(OrderService.class);
    private static final BigDecimal ZERO = BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
    private static final Map<OrderStatus, List<OrderStatus>> VALID_STATUS_TRANSITIONS = buildStatusTransitions();

    private final OrderRepository orderRepository;
    private final OrderItemRepository orderItemRepository;
    private final ProductRepository productRepository;
    private final CartRepository cartRepository;
    private final CartItemRepository cartItemRepository;

    public OrderService(
        OrderRepository orderRepository,
        OrderItemRepository orderItemRepository,
        ProductRepository productRepository,
        CartRepository cartRepository,
        CartItemRepository cartItemRepository
    ) {
        this.orderRepository = orderRepository;
        this.orderItemRepository = orderItemRepository;
        this.productRepository = productRepository;
        this.cartRepository = cartRepository;
        this.cartItemRepository = cartItemRepository;
    }

    public OrderDTO checkout(Long userId, CheckoutRequestDTO checkoutRequest) {
        Objects.requireNonNull(checkoutRequest, "checkoutRequest must not be null");
        ShippingAddressDTO shippingAddress = Optional.ofNullable(checkoutRequest.getShippingAddress()).orElseThrow(() ->
            new InvalidCartOperationException("Shipping address is required for checkout")
        );

        Cart cart = loadActiveCartWithItems(userId);
        ensureCartIsPurchasable(cart);

        CheckoutTotals totals = calculateTotals(cart, checkoutRequest);
        applyPromotions(totals, checkoutRequest.getPromoCode());

        Order order = buildOrderFromCart(
            cart,
            shippingAddress,
            checkoutRequest.getBillingAddress(),
            totals,
            checkoutRequest.getPromoCode()
        );
        persistOrder(order);

        decrementInventory(cart);
        finalizeCartAfterCheckout(cart);

        Order reloaded = orderRepository.findOneWithItemsById(order.getId()).orElse(order);
        return toOrderDto(reloaded);
    }

    public OrderDTO createOrderFromCart(Long userId, ShippingAddressDTO shippingAddress) {
        Cart cart = loadActiveCartWithItems(userId);
        ensureCartIsPurchasable(cart);

        CheckoutRequestDTO defaultRequest = new CheckoutRequestDTO();
        defaultRequest.setShippingAddress(shippingAddress);
        defaultRequest.setBillingAddress(shippingAddress);
        CheckoutTotals totals = calculateTotals(cart, defaultRequest);
        applyPromotions(totals, null);

        Order order = buildOrderFromCart(cart, shippingAddress, shippingAddress, totals, null);
        persistOrder(order);

        return toOrderDto(orderRepository.findOneWithItemsById(order.getId()).orElse(order));
    }

    @Transactional(readOnly = true)
    public OrderDTO getOrderById(Long orderId, Long userId) {
        Order order = orderRepository
            .findOneWithItemsByIdAndUserId(orderId, userId)
            .orElseThrow(() -> new ResourceNotFoundException("Order not found for user"));
        return toOrderDto(order);
    }

    @Transactional(readOnly = true)
    public Page<OrderDTO> getUserOrders(Long userId, Pageable pageable) {
        return orderRepository.findAllByUserIdOrderByOrderDateDesc(userId, pageable).map(this::toOrderDto);
    }

    public OrderDTO updateOrderStatus(Long orderId, OrderStatus newStatus) {
        Order order = orderRepository.findOneWithItemsById(orderId).orElseThrow(() -> new ResourceNotFoundException("Order not found"));
        if (newStatus == null) {
            throw new InvalidOrderOperationException("New status must be provided");
        }

        validateStatusTransition(order.getStatus(), newStatus);
        order.setStatus(newStatus);

        orderRepository.save(order);
        sendStatusNotification(order);

        return toOrderDto(order);
    }

    public OrderDTO cancelOrder(Long orderId, Long userId) {
        Order order = orderRepository
            .findOneWithItemsByIdAndUserId(orderId, userId)
            .orElseThrow(() -> new ResourceNotFoundException("Order not found for user"));

        if (!canCancel(order.getStatus())) {
            throw new InvalidOrderOperationException("Order cannot be cancelled in status " + order.getStatus());
        }

        restoreInventory(order);
        order.setStatus(OrderStatus.CANCELLED);
        orderRepository.save(order);

        return toOrderDto(order);
    }

    private void finalizeCartAfterCheckout(Cart cart) {
        cartItemRepository.deleteByCartId(cart.getId());
        Optional.ofNullable(cart.getItems()).ifPresent(Set::clear);
        cart.setStatus(CartStatus.CONVERTED);
        cart.setLastModifiedDate(Instant.now());
        cartRepository.save(cart);
    }

    private void decrementInventory(Cart cart) {
        for (CartItem item : cart.getItems()) {
            Product product = productRepository
                .findByIdForUpdate(item.getProduct().getId())
                .orElseThrow(() -> new ResourceNotFoundException("Product not found: " + item.getProduct().getId()));

            if (product.getStockQuantity() < item.getQuantity()) {
                throw new InsufficientStockException(
                    "Insufficient stock for product " + product.getSku() + " (requested " + item.getQuantity() + ")"
                );
            }

            product.setStockQuantity(product.getStockQuantity() - item.getQuantity());
            if (product.getStockQuantity() <= 0) {
                product.setStockQuantity(0);
                product.setIsActive(false);
            }
            productRepository.save(product);
        }
    }

    private void restoreInventory(Order order) {
        List<OrderItem> orderItems = orderItemRepository.findByOrderId(order.getId());
        for (OrderItem item : orderItems) {
            Product product = productRepository
                .findByIdForUpdate(item.getProduct().getId())
                .orElseThrow(() -> new ResourceNotFoundException("Product not found: " + item.getProduct().getId()));

            product.setStockQuantity(product.getStockQuantity() + item.getQuantity());
            if (product.getStockQuantity() > 0) {
                product.setIsActive(true);
            }
            productRepository.save(product);
        }
    }

    private void persistOrder(Order order) {
        Order saved = orderRepository.save(order);
        orderItemRepository.saveAll(saved.getItems());
        orderRepository.flush();
        orderItemRepository.flush();
    }

    private Order buildOrderFromCart(
        Cart cart,
        ShippingAddressDTO shippingAddress,
        ShippingAddressDTO billingAddress,
        CheckoutTotals totals,
        String promoCode
    ) {
        Order order = new Order();
        order.setOrderNumber(generateOrderNumber());
        order.setStatus(OrderStatus.PENDING);
        order.setOrderDate(Instant.now());
        order.setUserId(cart.getUserId());
        order.setShippingAddress(formatAddress(shippingAddress));
        order.setBillingAddress(formatAddress(billingAddress));
        order.setTotalAmount(totals.total);
        order.setSubtotalAmount(totals.subtotal);
        order.setTaxAmount(totals.tax);
        order.setShippingAmount(totals.shipping);
        order.setDiscountAmount(totals.discount);

        Set<CartItem> items = cart.getItems();
        order.setItems(items.stream().map(cartItem -> toOrderItem(cartItem, order)).collect(Collectors.toSet()));

        LOG.debug(
            "Prepared order {} for user {} with subtotal {} shipping {} tax {} discount {} via promo {}",
            order.getOrderNumber(),
            order.getUserId(),
            totals.subtotal,
            totals.shipping,
            totals.tax,
            totals.discount,
            promoCode
        );
        return order;
    }

    private OrderItem toOrderItem(CartItem cartItem, Order order) {
        OrderItem orderItem = new OrderItem();
        orderItem.setOrder(order);
        orderItem.setProduct(cartItem.getProduct());
        orderItem.setQuantity(cartItem.getQuantity());
        orderItem.setUnitPrice(cartItem.getUnitPrice());
        orderItem.setTotalPrice(cartItem.getTotalPrice());
        return orderItem;
    }

    private CheckoutTotals calculateTotals(Cart cart, CheckoutRequestDTO request) {
        BigDecimal subtotal = cart
            .getItems()
            .stream()
            .map(item -> item.getUnitPrice().multiply(BigDecimal.valueOf(item.getQuantity())))
            .reduce(BigDecimal.ZERO, BigDecimal::add)
            .setScale(2, RoundingMode.HALF_UP);

        BigDecimal taxRate = Optional.ofNullable(request.getTaxRate()).orElse(BigDecimal.ZERO);
        if (taxRate.compareTo(BigDecimal.ZERO) < 0) {
            throw new InvalidCartOperationException("Tax rate cannot be negative");
        }
        if (taxRate.compareTo(BigDecimal.ONE) > 0) {
            // interpret >1 values as percentage
            taxRate = taxRate.divide(BigDecimal.valueOf(100), 4, RoundingMode.HALF_UP);
        }

        BigDecimal tax = subtotal.multiply(taxRate).setScale(2, RoundingMode.HALF_UP);
        BigDecimal shipping = Optional.ofNullable(request.getShippingAmount()).orElse(ZERO).setScale(2, RoundingMode.HALF_UP);
        BigDecimal discount = Optional.ofNullable(request.getDiscountAmount()).orElse(ZERO).setScale(2, RoundingMode.HALF_UP);
        if (discount.compareTo(BigDecimal.ZERO) < 0) {
            throw new InvalidCartOperationException("Discount cannot be negative");
        }
        if (discount.compareTo(subtotal.add(tax).add(shipping)) > 0) {
            discount = subtotal.add(tax).add(shipping);
        }

        CheckoutTotals totals = new CheckoutTotals(subtotal, tax, shipping, discount);
        totals.recalculateTotal();
        return totals;
    }

    private void applyPromotions(CheckoutTotals totals, String promoCode) {
        if (promoCode == null || promoCode.isBlank()) {
            totals.recalculateTotal();
            return;
        }
        String normalized = promoCode.trim().toUpperCase(Locale.ROOT);
        switch (normalized) {
            case "FREESHIP":
                totals.shipping = BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
                break;
            case "TENOFF":
                totals.discount = totals.discount.add(totals.subtotal.multiply(new BigDecimal("0.10"))).setScale(2, RoundingMode.HALF_UP);
                break;
            default:
                LOG.debug("Promo code {} not recognised; no adjustments applied", promoCode);
        }
        totals.recalculateTotal();
    }

    private String formatAddress(ShippingAddressDTO address) {
        if (address == null) {
            return null;
        }
        List<String> parts = new ArrayList<>();
        addIfPresent(parts, address.getFullName());
        addIfPresent(parts, address.getLine1());
        addIfPresent(parts, address.getLine2());
        addIfPresent(parts, joinNonBlank(address.getCity(), address.getState(), address.getPostalCode()));
        addIfPresent(parts, address.getCountry());
        addIfPresent(parts, address.getPhone());
        return String.join("\n", parts);
    }

    private String joinNonBlank(String... values) {
        return java.util.Arrays.stream(values).filter(value -> value != null && !value.isBlank()).collect(Collectors.joining(", "));
    }

    private void addIfPresent(List<String> parts, String value) {
        if (value != null && !value.isBlank()) {
            parts.add(value.trim());
        }
    }

    private Cart loadActiveCartWithItems(Long userId) {
        return cartRepository
            .findOneWithItemsByUserIdAndStatus(userId, CartStatus.ACTIVE)
            .orElseThrow(() -> new ResourceNotFoundException("Active cart not found for user " + userId));
    }

    private void ensureCartIsPurchasable(Cart cart) {
        if (cart.getItems() == null || cart.getItems().isEmpty()) {
            throw new InvalidCartOperationException("Cart does not contain any items");
        }
        for (CartItem cartItem : cart.getItems()) {
            Product product = productRepository
                .findById(cartItem.getProduct().getId())
                .orElseThrow(() -> new ResourceNotFoundException("Product not found: " + cartItem.getProduct().getId()));
            if (Boolean.FALSE.equals(product.getIsActive())) {
                throw new InvalidCartOperationException("Product " + product.getSku() + " is inactive");
            }
            if (product.getStockQuantity() < cartItem.getQuantity()) {
                throw new InsufficientStockException(
                    "Insufficient stock for product " + product.getSku() + " (requested " + cartItem.getQuantity() + ")"
                );
            }
        }
    }

    private OrderDTO toOrderDto(Order order) {
        OrderDTO dto = new OrderDTO();
        dto.setId(order.getId());
        dto.setOrderNumber(order.getOrderNumber());
        dto.setStatus(order.getStatus());
        dto.setOrderDate(order.getOrderDate());
        dto.setShippingAddress(order.getShippingAddress());
        dto.setBillingAddress(order.getBillingAddress());
        dto.setUserId(order.getUserId());
        dto.setSubtotal(Optional.ofNullable(order.getSubtotalAmount()).orElse(computeSubtotal(order)));
        dto.setTax(Optional.ofNullable(order.getTaxAmount()).orElse(ZERO));
        dto.setShipping(Optional.ofNullable(order.getShippingAmount()).orElse(ZERO));
        dto.setDiscount(Optional.ofNullable(order.getDiscountAmount()).orElse(ZERO));
        dto.setTotal(Optional.ofNullable(order.getTotalAmount()).orElse(ZERO));

        order
            .getItems()
            .forEach(item -> {
                OrderItemDTO itemDTO = new OrderItemDTO();
                itemDTO.setId(item.getId());
                itemDTO.setQuantity(item.getQuantity());
                itemDTO.setUnitPrice(item.getUnitPrice());
                itemDTO.setTotalPrice(item.getTotalPrice());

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
            });
        return dto;
    }

    private BigDecimal computeSubtotal(Order order) {
        return order
            .getItems()
            .stream()
            .map(item -> Optional.ofNullable(item.getTotalPrice()).orElse(ZERO))
            .reduce(ZERO, BigDecimal::add)
            .setScale(2, RoundingMode.HALF_UP);
    }

    private void validateStatusTransition(OrderStatus currentStatus, OrderStatus newStatus) {
        List<OrderStatus> allowed = VALID_STATUS_TRANSITIONS.getOrDefault(currentStatus, List.of());
        if (!allowed.contains(newStatus)) {
            throw new InvalidOrderOperationException("Cannot transition order from " + currentStatus + " to " + newStatus);
        }
    }

    private boolean canCancel(OrderStatus status) {
        return status == OrderStatus.PENDING || status == OrderStatus.CONFIRMED || status == OrderStatus.SHIPPED;
    }

    private static Map<OrderStatus, List<OrderStatus>> buildStatusTransitions() {
        Map<OrderStatus, List<OrderStatus>> transitions = new EnumMap<>(OrderStatus.class);
        transitions.put(OrderStatus.PENDING, List.of(OrderStatus.CONFIRMED, OrderStatus.CANCELLED));
        transitions.put(OrderStatus.CONFIRMED, List.of(OrderStatus.SHIPPED, OrderStatus.CANCELLED));
        transitions.put(OrderStatus.SHIPPED, List.of(OrderStatus.DELIVERED, OrderStatus.CANCELLED));
        transitions.put(OrderStatus.DELIVERED, List.of());
        transitions.put(OrderStatus.CANCELLED, List.of());
        return transitions;
    }

    private String generateOrderNumber() {
        return "ORD-" + UUID.randomUUID().toString().replace("-", "").substring(0, 12).toUpperCase(Locale.ROOT);
    }

    private void sendStatusNotification(Order order) {
        LOG.info("Order {} status updated to {}", order.getOrderNumber(), order.getStatus());
    }

    private static final class CheckoutTotals {

        private BigDecimal subtotal;
        private BigDecimal tax;
        private BigDecimal shipping;
        private BigDecimal discount;
        private BigDecimal total = BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);

        private CheckoutTotals(BigDecimal subtotal, BigDecimal tax, BigDecimal shipping, BigDecimal discount) {
            this.subtotal = nonNullOrZero(subtotal);
            this.tax = nonNullOrZero(tax);
            this.shipping = nonNullOrZero(shipping);
            this.discount = nonNullOrZero(discount);
        }

        private void recalculateTotal() {
            BigDecimal computed = subtotal.add(tax).add(shipping).subtract(discount);
            if (computed.compareTo(BigDecimal.ZERO) < 0) {
                computed = BigDecimal.ZERO;
            }
            this.total = computed.setScale(2, RoundingMode.HALF_UP);
        }

        private static BigDecimal nonNullOrZero(BigDecimal value) {
            return Optional.ofNullable(value).orElse(BigDecimal.ZERO).setScale(2, RoundingMode.HALF_UP);
        }
    }
}
