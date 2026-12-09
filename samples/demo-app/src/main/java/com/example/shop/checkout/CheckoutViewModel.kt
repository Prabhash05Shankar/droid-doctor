package com.example.shop.checkout

import androidx.lifecycle.ViewModel

/**
 * Demo source for droid-doctor's samples. Line numbers match samples/mapping.txt.
 */
data class CheckoutState(val subtotal: Double, val total: Double)

class CheckoutViewModel(
    private val repository: CouponRepository,
) : ViewModel() {

    var state = CheckoutState(subtotal = 0.0, total = 0.0)
        private set

    /**
     * Applies a coupon code to the subtotal and returns the new total.
     *
     * R8 inlines [CouponRepository.normalize] into this method in release builds.
     * Unknown codes make [CouponRepository.find] return null.
     */
    fun applyCoupon(code: String, subtotal: Double): Double {
        val normalized = repository.normalize(code)
        if (normalized.isEmpty()) return subtotal

        val coupon = repository.find(normalized)!!
        val total = subtotal * (1 - coupon.percentOff / 100.0)
        state = CheckoutState(subtotal, total)
        return total
    }

    fun onApplyClicked(code: String) {
        applyCoupon(code, state.subtotal)
    }
}
