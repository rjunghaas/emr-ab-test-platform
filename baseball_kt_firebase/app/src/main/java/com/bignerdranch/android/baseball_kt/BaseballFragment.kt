package com.bignerdranch.android.baseball_kt

import android.content.Context
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.lifecycle.Observer
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import com.google.firebase.analytics.FirebaseAnalytics
import com.google.firebase.installations.FirebaseInstallations
import com.google.firebase.ktx.Firebase
import com.google.firebase.remoteconfig.FirebaseRemoteConfig
import com.google.firebase.remoteconfig.ktx.remoteConfig
import com.google.firebase.remoteconfig.ktx.remoteConfigSettings
import com.stripe.android.PaymentConfiguration
import com.stripe.android.model.ConfirmPaymentIntentParams
import com.stripe.android.payments.paymentlauncher.PaymentLauncher
import com.stripe.android.payments.paymentlauncher.PaymentResult
import kotlinx.coroutines.launch
import com.snowplowanalytics.snowplow.Snowplow
import com.snowplowanalytics.snowplow.configuration.NetworkConfiguration
import com.snowplowanalytics.snowplow.configuration.TrackerConfiguration
import com.snowplowanalytics.snowplow.controller.TrackerController
import com.snowplowanalytics.snowplow.event.SelfDescribing
import com.snowplowanalytics.snowplow.network.HttpMethod
import com.snowplowanalytics.snowplow.payload.SelfDescribingJson

private const val TAG = "BaseballFragment"

// Snowplow collector URL — set SNOWPLOW_COLLECTOR_URL in local.properties
private val COLLECTOR_URL get() = BuildConfig.SNOWPLOW_COLLECTOR_URL

// Fragment for player search and VORP calculation
class BaseballFragment : Fragment() {
    interface Callbacks {
        fun onPlayerSelected(playerName: String, playerId: Int)
    }

    private var callbacks: Callbacks? = null
    private lateinit var playerSearch: EditText
    private lateinit var playerName: TextView
    private lateinit var submitButton: Button
    private lateinit var detailButton: Button
    private lateinit var startDateField: EditText
    private lateinit var endDateField: EditText
    private lateinit var vorpResult: TextView

    private lateinit var paymentIntentClientSecret: String
    private lateinit var cardInputWidget: com.stripe.android.view.CardInputWidget
    private lateinit var paymentLauncher: PaymentLauncher
    private lateinit var paymentButton: Button
    private lateinit var donateText: TextView
    private lateinit var thankYouText: TextView

    private lateinit var analytics: FirebaseAnalytics
    private lateinit var remoteConfig: FirebaseRemoteConfig
    private lateinit var experiment_id: String
    private lateinit var variant_id: String

    private lateinit var spTracker: TrackerController

    private val baseballViewModel: BaseballViewModel by lazy {
        ViewModelProvider(this).get(BaseballViewModel::class.java)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Initialize Stripe
        val paymentConfiguration = getActivity()?.let { PaymentConfiguration.getInstance(it.getApplicationContext()) }
        paymentLauncher = PaymentLauncher.Companion.create(this, paymentConfiguration!!.publishableKey, paymentConfiguration.stripeAccountId, ::onPaymentResult)

        // Initialize Firebase Analytics
        analytics = requireActivity().let { FirebaseAnalytics.getInstance(it.getApplicationContext()) }!!

        // Initialize Firebase Remote Config with a 1 hour refresh
        remoteConfig = Firebase.remoteConfig
        val configSettings = remoteConfigSettings {
            minimumFetchIntervalInSeconds = 0
        }
        remoteConfig.setConfigSettingsAsync(configSettings)

        // Set up hashmap with values that we may change with Remote Config and store those as default.
        // experiment_id and variant_id must be here — they are lateinit vars and the app will crash
        // if fetchAndActivate fails before they are set.
        val defaults: HashMap<String, Any> = hashMapOf(
            "donateText" to "Please donate",
            "experiment_id" to "none",
            "variant_id" to "control"
        )
        remoteConfig.setDefaultsAsync(defaults)
        logInstallationAuthToken()

        // Initialize Snowplow Tracker
        val networkConfig = NetworkConfiguration(COLLECTOR_URL, HttpMethod.POST)
        val trackerConfig = TrackerConfiguration("com.bignerdranch.android.baseball_kt")
        spTracker = Snowplow.createTracker(requireContext(), "baseballTracker", networkConfig, trackerConfig)
    }

    override fun onAttach(context: Context) {
        super.onAttach(context)
        callbacks = context as Callbacks?
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View?{
        val view = inflater.inflate(R.layout.fragment_baseball, container, false)
        playerSearch = view.findViewById(R.id.player_name_search) as EditText
        playerName = view.findViewById(R.id.player_name_result) as TextView

        startDateField = view.findViewById(R.id.start_date_field) as EditText
        endDateField = view.findViewById(R.id.end_date_field) as EditText
        submitButton = view.findViewById(R.id.submit_button) as Button
        detailButton = view.findViewById(R.id.detail_button) as Button
        vorpResult = view.findViewById(R.id.vorp_result) as TextView

        cardInputWidget = view.findViewById(R.id.cardInputWidget) as com.stripe.android.view.CardInputWidget
        paymentButton = view.findViewById(R.id.payButton) as Button
        donateText = view.findViewById(R.id.donateText) as TextView
        thankYouText = view.findViewById(R.id.thankYouText) as TextView

        // Example usage of Remote Config to fetch value from back-end
        donateText.text = "Please Donate now"
        remoteConfig.fetchAndActivate().addOnCompleteListener(requireActivity()) { task ->
            if(task.isSuccessful) {
                val value = remoteConfig.getString("donateText")
                experiment_id = remoteConfig.getString("experiment_id")
                variant_id = remoteConfig.getString("variant_id")
                Log.d(TAG, "experiment_id: $experiment_id, variant_id: $variant_id")
                donateText.text = value
            } else {
                Log.d(TAG, "Firebase fetch failed")
            }
        }

        startCheckout()

        return view
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        // Set an observer on baseballViewModel.searchLiveData that will take any changes to LiveData, get name and id values, set current Player, and update UI
        baseballViewModel.searchLiveData.observe(viewLifecycleOwner, Observer { searchResponse ->
            // Separate searchResponse into name and id
            val resList = searchResponse.split(",")
            val name = resList[0]
            val id = resList[1].toInt()

            baseballViewModel.setPlayer(name, id)
            playerName.text = baseballViewModel.getPlayer()
        })

        // Set an observer on baseballViewModel.vorpLiveData that will take any changes to LiveData and get updated VORP value to make changes to UI
        baseballViewModel.vorpLiveData.observe(viewLifecycleOwner, Observer { vorpResponse ->
            vorpResult.text = vorpResponse
        })
    }

    // Set up a TextWatcher on the Player Search EditText that will call baseballViewModel.search() when it is changed
    override fun onStart() {
        super.onStart()

        // Add observer for searchText that will trigger baseballViewModel.search() when user enters text
        val searchTextWatcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {
                // This space intentionally left blank
            }

            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                baseballViewModel.search(s.toString())
            }

            override fun afterTextChanged(s: Editable?) {
                // This space intentionally left blank
            }
        }

        // setOnClickListeners for startDateField and endDateField to validate that text entered is a valid date, once it is valid, save it to BaseballViewModel
        val startDateTextWatcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {
                // This space intentionally left blank
            }

            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                // Check that text is a valid date
                val startDateStr: String = s.toString()
                if(validateDate(startDateStr)){
                    // if text is valid date, add to startDate
                    baseballViewModel.setDate(startDateStr, true)
                }
            }

            override fun afterTextChanged(s: Editable?) {
                // This space intentionally left blank
            }
        }

        val endDateTextWatcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {
                // This space intentionally left blank
            }

            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                // Check that text is a valid date
                val endDateStr: String = s.toString()
                if(validateDate(endDateStr)){
                    // if text is valid date, add to startDate
                    baseballViewModel.setDate(endDateStr, false)
                }
            }

            override fun afterTextChanged(s: Editable?) {
                // This space intentionally left blank
            }
        }

        submitButton.setOnClickListener {
            // Google Analytics Tracker
            analytics.logEvent("player_vorp_query", null)

            // Snowplow tracking with properties for experiment and variant ID
            val properties: HashMap<String, Any> = hashMapOf(
                "event" to "Vorp_submit",
                "experiment_id" to experiment_id,
                "variant_id" to variant_id
            )
            val eventData = SelfDescribingJson(
                "iglu:com.bignerdranch.android.baseball_kt/test_custom_event/jsonschema/1-0-0",
                properties
            )

            // Send event to Snowplow collector
            spTracker.track(SelfDescribing(eventData))

            // Get values from startDateField and endDateField
            val startDate: String = baseballViewModel.getStartDate()
            val endDate: String = baseballViewModel.getEndDate()

            // Get current player id and pass id, startDate, and endDate to BaseballViewModel.getVorp()
            val id: String = baseballViewModel.getPlayerId().toString()
            baseballViewModel.getVorp(startDate, endDate, id)
        }

        detailButton.setOnClickListener {
            val playerName: String = baseballViewModel.getPlayer()
            val playerId: Int = baseballViewModel.getPlayerId()
            callbacks?.onPlayerSelected(playerName, playerId)
        }

        playerSearch.addTextChangedListener(searchTextWatcher)
        startDateField.addTextChangedListener(startDateTextWatcher)
        endDateField.addTextChangedListener(endDateTextWatcher)
    }

    override fun onDetach() {
        super.onDetach()
        callbacks = null
    }

    fun validateDate(dateStr: String): Boolean {
        val dateList: List<String> = dateStr.split("/")

        if(dateList.size == 3) {
            val month: String = dateList[0]
            val day: String = dateList[1]
            var year: String = dateList[2]

            // Handle if year is empty, so toInt() in if-clause does not crash app
            if(year == ""){
                year = "0"
            }

            // Check that there are 3 elements (month, day, year) and that each of their values makes sense
            if(dateList.size == 3 && year.toInt() >= 1900 && month.toInt() <= 12 && day.toInt() <= 31) {
                return true
            }
        }
        return false
    }

    private fun startCheckout() {
        // Create a payment intent by calling server's /create-payment-intent/ endpoint
        ApiClient().createPaymentIntent("card", completion = {
            paymentIntentClientSecret, error ->
            // OkHttp callbacks run on a background thread — marshal UI updates to main thread
            activity?.runOnUiThread {
                paymentIntentClientSecret?.let {
                    this.paymentIntentClientSecret = it
                }
                // Stripe /create-payment-intent/ not implemented in demo backend — suppress error display
                // error?.let { thankYouText.text = "Error: $error" }
            }
        })

        // Confirm the PaymentIntent with the card widget
        paymentButton.setOnClickListener {
            cardInputWidget.paymentMethodCreateParams?.let { params ->
                val confirmParams = ConfirmPaymentIntentParams.createWithPaymentMethodCreateParams(params, paymentIntentClientSecret)
                lifecycleScope.launch {
                    paymentLauncher.confirm(confirmParams)
                }
            }
        }
    }

    private fun onPaymentResult(paymentResult: PaymentResult) {
        val message = when(paymentResult) {
            is PaymentResult.Completed -> {
                "Completed!"
            }
            is PaymentResult.Canceled -> {
                "Canceled!"
            }
            is PaymentResult.Failed -> {
                "Failed: " + paymentResult.throwable.message
            }
        }
        thankYouText.text = "Payment Result: " + message
    }

    // Helper function to get auth token for device-specific Firebase testing
    private fun logInstallationAuthToken() {
        FirebaseInstallations.getInstance().getToken(true)
            .addOnCompleteListener { task ->
                if(task.isSuccessful) {
                    Log.d("Installations", "Installation auth token: " + task.result?.token)
                } else {
                    Log.e("Installations", "Unable to get Installation auth token")
                }
            }
    }
}