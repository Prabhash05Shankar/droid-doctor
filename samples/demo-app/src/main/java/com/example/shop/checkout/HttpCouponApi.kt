package com.example.shop.checkout

import okhttp3.OkHttpClient
import okhttp3.Request

interface CouponApi {
    fun fetchAll(): Map<String, Coupon>
}

class HttpCouponApi(private val client: OkHttpClient) : CouponApi {

    override fun fetchAll(): Map<String, Coupon> {
        val request = Request.Builder().url("https://api.example.com/coupons").build()
        val body = client.newCall(request).execute().use { it.body!!.string() }
        return CouponJson.parse(body)
    }
}
