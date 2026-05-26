package com.bignerdranch.android.baseball_kt

import androidx.appcompat.app.AppCompatActivity
import android.os.Bundle
import android.util.Log
import com.google.firebase.analytics.FirebaseAnalytics
import com.stripe.android.PaymentConfiguration

private const val TAG = "MainActivity"
val BackendUrl = BuildConfig.API_BASE_URL

class MainActivity : AppCompatActivity(), BaseballFragment.Callbacks {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Create Stripe PaymentConfiguration object with public key
        PaymentConfiguration.init(applicationContext, "pk_test_51H7RzNBenMqSox62tZ1T7ii9JDJP27gMa4WiHq2Rib3iXkdR9ob6XQdwkvdHAWadel44kaTvDus1roAlREMGYRSO00b61wlMdB")

        setContentView(R.layout.activity_main)
        val currentFragment = supportFragmentManager.findFragmentById(R.id.fragment_container)

        if(currentFragment == null) {
            val fragment = BaseballFragment()
            supportFragmentManager.beginTransaction().add(R.id.fragment_container, fragment).commit()

        }
    }

    override fun onPlayerSelected(playerName: String, playerId: Int) {
        val fragment = PlayerDetailFragment.newInstance(playerName, playerId)
        supportFragmentManager.beginTransaction().replace(R.id.fragment_container, fragment).addToBackStack(null).commit()
    }
}