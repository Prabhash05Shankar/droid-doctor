package com.example.shop.checkout

data class Coupon(val code: String, val percentOff: Int)

class CouponRepository(
    private val coupons: Map<String, Coupon> = emptyMap(),
) {

    fun normalize(code: String): String {
        val trimmed = code.trim().uppercase()
        require(trimmed.isNotBlank()) { "Coupon code must not be blank" }
        return trimmed
    }

    /** Returns null when the code is unknown. */
    fun find(code: String): Coupon? {
        return coupons[code]
    }
}
