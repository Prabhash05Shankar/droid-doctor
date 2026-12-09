package com.example.shop.checkout

import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.EditText
import androidx.fragment.app.Fragment

class CheckoutFragment : Fragment(R.layout.fragment_checkout) {

    private val viewModel = CheckoutViewModel(CouponRepository())

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val codeInput = view.findViewById<EditText>(R.id.coupon_code)
        view.findViewById<Button>(R.id.apply_coupon).setOnClickListener {
            viewModel.onApplyClicked(codeInput.text.toString())
        }
    }
}
