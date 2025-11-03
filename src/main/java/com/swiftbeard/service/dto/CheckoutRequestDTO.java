package com.swiftbeard.service.dto;

import java.io.Serializable;
import java.math.BigDecimal;

/**
 * Request payload for the checkout process.
 */
public class CheckoutRequestDTO implements Serializable {

    private ShippingAddressDTO shippingAddress;
    private ShippingAddressDTO billingAddress;
    private BigDecimal shippingAmount;
    private BigDecimal taxRate;
    private BigDecimal discountAmount;
    private String promoCode;

    public ShippingAddressDTO getShippingAddress() {
        return shippingAddress;
    }

    public void setShippingAddress(ShippingAddressDTO shippingAddress) {
        this.shippingAddress = shippingAddress;
    }

    public ShippingAddressDTO getBillingAddress() {
        return billingAddress;
    }

    public void setBillingAddress(ShippingAddressDTO billingAddress) {
        this.billingAddress = billingAddress;
    }

    public BigDecimal getShippingAmount() {
        return shippingAmount;
    }

    public void setShippingAmount(BigDecimal shippingAmount) {
        this.shippingAmount = shippingAmount;
    }

    public BigDecimal getTaxRate() {
        return taxRate;
    }

    public void setTaxRate(BigDecimal taxRate) {
        this.taxRate = taxRate;
    }

    public BigDecimal getDiscountAmount() {
        return discountAmount;
    }

    public void setDiscountAmount(BigDecimal discountAmount) {
        this.discountAmount = discountAmount;
    }

    public String getPromoCode() {
        return promoCode;
    }

    public void setPromoCode(String promoCode) {
        this.promoCode = promoCode;
    }
}
