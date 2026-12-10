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
        return synchronized(lock) { coupons[code] ?: cache[code] }
    }

    private val lock = Any()
    private val cache = mutableMapOf<String, Coupon>()

    /** Refreshes coupons from the server. Bug: holds [lock] for the whole network call. */
    fun sync(api: CouponApi) {
        synchronized(lock) {
            val fresh = api.fetchAll()
            cache.putAll(fresh)
        }
    }
}
