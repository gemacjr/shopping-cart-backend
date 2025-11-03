package com.swiftbeard.domain;

import java.util.Random;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

public class CartTestSamples {

    private static final Random random = new Random();
    private static final AtomicLong longCount = new AtomicLong(random.nextInt() + (2 * Integer.MAX_VALUE));

    public static Cart getCartSample1() {
        return new Cart().id(1L).userId(1L).sessionId("sessionId1");
    }

    public static Cart getCartSample2() {
        return new Cart().id(2L).userId(2L).sessionId("sessionId2");
    }

    public static Cart getCartRandomSampleGenerator() {
        return new Cart().id(longCount.incrementAndGet()).userId(longCount.incrementAndGet()).sessionId(UUID.randomUUID().toString());
    }
}
