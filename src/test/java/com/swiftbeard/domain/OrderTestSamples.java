package com.swiftbeard.domain;

import java.util.Random;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

public class OrderTestSamples {

    private static final Random random = new Random();
    private static final AtomicLong longCount = new AtomicLong(random.nextInt() + (2 * Integer.MAX_VALUE));

    public static Order getOrderSample1() {
        return new Order().id(1L).orderNumber("orderNumber1").userId(1L);
    }

    public static Order getOrderSample2() {
        return new Order().id(2L).orderNumber("orderNumber2").userId(2L);
    }

    public static Order getOrderRandomSampleGenerator() {
        return new Order().id(longCount.incrementAndGet()).orderNumber(UUID.randomUUID().toString()).userId(longCount.incrementAndGet());
    }
}
