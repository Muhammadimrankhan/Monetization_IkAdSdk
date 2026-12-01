package com.monetization.ikadplugin.subscription

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.text.TextUtils
import android.util.Log
import androidx.core.net.toUri
import com.android.billingclient.api.AcknowledgePurchaseParams
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingClientStateListener
import com.android.billingclient.api.BillingFlowParams
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.PendingPurchasesParams
import com.android.billingclient.api.ProductDetails
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.PurchasesResponseListener
import com.android.billingclient.api.PurchasesUpdatedListener
import com.android.billingclient.api.QueryProductDetailsParams
import com.android.billingclient.api.QueryPurchasesParams
import com.monetization.ikadplugin.one_time_purchase.ProductsPurchaseHelper
import com.monetization.ikadplugin.pref.AdSharedPreference
import com.monetization.ikadplugin.subscription.SubscriptionConstant.MONTHLY_SUBSCRIPTION_ID
import com.monetization.ikadplugin.subscription.SubscriptionConstant.SUBSCRIBED_PRODUCT_ID
import com.monetization.ikadplugin.subscription.SubscriptionConstant.WEEKLY_SUBSCRIPTION_ID
import com.monetization.ikadplugin.subscription.SubscriptionConstant.YEARLY_SUBSCRIPTION_ID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class SubscriptionModel(val productsList: Map<String, ProductDetails> = emptyMap())

class SubscriptionHelper(
) : PurchasesUpdatedListener {
    private val ioScope = CoroutineScope(Dispatchers.IO)
    companion object {
        @Volatile
        private var INSTANCE: SubscriptionHelper? = null

        fun getInstance(): SubscriptionHelper {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: SubscriptionHelper().also {
                    INSTANCE = it
                }
            }
        }
    }
    private lateinit var appContext: Context

    fun initBilling(context: Context) {
        if (!::appContext.isInitialized) {
            appContext = context.applicationContext
            connectBilling()
        }
    }

    private fun requireContext(): Context {
        check(::appContext.isInitialized) {
            "ProductsPurchaseHelper is not initialized. Call ProductsPurchaseHelper.getInstance().init(context) first."
        }
        return appContext
    }
    private var isBillingReady: Boolean = false
    private lateinit var subscriptionClient: BillingClient
    private var subscribeProductToken = ""

    private val _productListFlow = MutableStateFlow(SubscriptionModel())
    val productListFlow = _productListFlow.asStateFlow()

    // SharedFlow (not Channel) so every collector sees subscription changes.
    private val _appSubscribed = MutableSharedFlow<Boolean>(replay = 1, extraBufferCapacity = 4)
    val appSubscribed: Flow<Boolean> = _appSubscribed.asSharedFlow()

    private val isBillingClientDead: Boolean get() = !::subscriptionClient.isInitialized
    val isBillingClientReady: Boolean
        get() = if (isBillingClientDead) {
            false
        } else subscriptionClient.isReady

    fun purchaseProduct(mActivity: Activity, skuDetails: ProductDetails) {
        try {
            if (isBillingClientDead) {
                return
            }
            val offerToken = skuDetails.subscriptionOfferDetails
                ?.firstOrNull()
                ?.offerToken ?: return
            com.monetization.ikadplugin.ads.AdKeys.skipNextOpenAd = true
            val responseCode = subscriptionClient.launchBillingFlow(
                mActivity, BillingFlowParams.newBuilder().setProductDetailsParamsList(
                    listOf(
                        BillingFlowParams.ProductDetailsParams.newBuilder()
                            .setProductDetails(skuDetails).setOfferToken(offerToken).build()
                    )
                ).build()
            ).responseCode
            if (responseCode == BillingClient.BillingResponseCode.OK) {
//                setAnalytics(mActivity, "subscription_plan_response ok")
                Log.d("Sub", "purchaseProduct: Subscribe_now_clicked")
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    fun changeSubscriptionPlan(mActivity: Activity, skuDetails: ProductDetails) {
        try {
            if (isBillingClientDead) {
                return
            }
            val offerToken = skuDetails.subscriptionOfferDetails?.get(0)!!.offerToken
            val list: MutableList<BillingFlowParams.ProductDetailsParams> = ArrayList()
            list.add(
                BillingFlowParams.ProductDetailsParams.newBuilder().setProductDetails(skuDetails)
                    .setOfferToken(offerToken).build()
            )
            val flowParams = BillingFlowParams.newBuilder().setSubscriptionUpdateParams(
                BillingFlowParams.SubscriptionUpdateParams.newBuilder()
                    .setOldPurchaseToken(subscribeProductToken)
                    .setSubscriptionReplacementMode(BillingFlowParams.SubscriptionUpdateParams.ReplacementMode.WITH_TIME_PRORATION)
                    .build()
            ).setProductDetailsParamsList(list).build()
            com.monetization.ikadplugin.ads.AdKeys.skipNextOpenAd = true
            if (subscriptionClient.launchBillingFlow(
                    mActivity, flowParams
                ).responseCode == BillingClient.BillingResponseCode.OK
            ) {
//                setAnalytics(mActivity, "subscription_plan_update_response ok")
                Log.d("Sub", "purchaseProduct: Subscribe_update_clicked")
            }
        } catch (e: Exception) {
            android.util.Log.w("IkAdSdk", "Ignored exception", e)
        }
    }

    fun querySubscriptionProducts() {
        if (isBillingClientDead) {
            return
        }
        if (isSubscriptionSupported) {
            val list: MutableList<QueryProductDetailsParams.Product> =
                ArrayList<QueryProductDetailsParams.Product>().apply {
                    add(
                        QueryProductDetailsParams.Product.newBuilder()
                            .setProductId(WEEKLY_SUBSCRIPTION_ID)
                            .setProductType(BillingClient.ProductType.SUBS).build()
                    )
                    add(
                        QueryProductDetailsParams.Product.newBuilder()
                            .setProductId(MONTHLY_SUBSCRIPTION_ID)
                            .setProductType(BillingClient.ProductType.SUBS).build()
                    )
                    add(
                        QueryProductDetailsParams.Product.newBuilder()
                            .setProductId(YEARLY_SUBSCRIPTION_ID)
                            .setProductType(BillingClient.ProductType.SUBS).build()
                    )
                }

            val queryProductDetailsParams =
                QueryProductDetailsParams.newBuilder().setProductList(list).build()
            if (isBillingClientDead) {
                return
            }
            subscriptionClient.queryProductDetailsAsync(queryProductDetailsParams) { p0, p1 ->
                if (p0.responseCode == BillingClient.BillingResponseCode.OK) {
                    if (p1.productDetailsList.isNotEmpty()) {
                        _productListFlow.update {
                            it.copy(
                                productsList = getSkuFromList(p1.productDetailsList)
                            )
                        }
                        querySubscriptionHistory()
                    }
                }
            }
        }
    }

    private fun getSkuFromList(list: MutableList<ProductDetails>): Map<String, ProductDetails> {
        val skuDetailList: MutableMap<String, ProductDetails> = HashMap()
        list.forEach {
            it.productId.let { sku ->
                if (!TextUtils.isEmpty(sku)) {
                    skuDetailList[sku] = it
                }
            }
        }
        return skuDetailList
    }

    private val isSubscriptionSupported: Boolean
        get() {
            if (isBillingClientDead) {
                return false
            }
            return if (!subscriptionClient.isReady) {
                false
            } else subscriptionClient.isFeatureSupported(BillingClient.FeatureType.SUBSCRIPTIONS).responseCode == BillingClient.BillingResponseCode.OK
        }
    val isSubscriptionUpdateSupported: Boolean
        get() {
            if (isBillingClientDead) {
                return false
            }
            return if (!subscriptionClient.isReady) {
                false
            } else subscriptionClient.isFeatureSupported(BillingClient.FeatureType.SUBSCRIPTIONS_UPDATE).responseCode == BillingClient.BillingResponseCode.OK
        }

    private fun resetAllPurchases() {
        val context = requireContext()
        subscribeProductToken = ""
        SUBSCRIBED_PRODUCT_ID = ""
        AdSharedPreference.getInstance(context).isSubscription = false
    }

    private fun getSku(skuList: MutableList<String>): String {
        return if (skuList.isNotEmpty()) {
            skuList[0]
        } else ""
    }

    private fun querySubscriptionHistory() {
        if (isBillingClientDead) {
            return
        }
        val featureResponseCode =
            subscriptionClient.isFeatureSupported(BillingClient.FeatureType.SUBSCRIPTIONS).responseCode
        if (featureResponseCode == BillingClient.BillingResponseCode.OK) {
            subscriptionClient.queryPurchasesAsync(
                QueryPurchasesParams.newBuilder().setProductType(BillingClient.ProductType.SUBS)
                    .build(), object : PurchasesResponseListener {
                    override fun onQueryPurchasesResponse(
                        p0: BillingResult, p1: MutableList<Purchase>
                    ) {
                        if (p0.responseCode != BillingClient.BillingResponseCode.OK) {
                            // A failed query says nothing about ownership: keep the cached state.
                            return
                        }
                        for (purchase in p1) {
                            if (purchase.purchaseState == Purchase.PurchaseState.PURCHASED && checkSubscriptionsId(
                                    getSku(purchase.products)
                                )
                            ) {
                                if (purchase.isAcknowledged) {
                                    setSubscribed(purchase)
                                    ioScope.launch {
                                        _appSubscribed.emit(true)
                                    }
                                } else {
                                    acknowledgedPurchase(purchase)
                                }
                                return
                            }
                        }
                        resetAllPurchases()
                        ioScope.launch {
                            _appSubscribed.emit(false)
                        }
                    }

                })
        } else if (featureResponseCode == BillingClient.BillingResponseCode.FEATURE_NOT_SUPPORTED) {
            // Only a definite "not supported" clears the subscription; a disconnected or
            // unavailable service is a temporary error and keeps the cached state.
            resetAllPurchases()
        }
    }

    fun setSubscribed(purchase: Purchase) {
        val context = requireContext()
        SUBSCRIBED_PRODUCT_ID = getSku(purchase.products)
        subscribeProductToken = purchase.purchaseToken
        AdSharedPreference.getInstance(context).isSubscription = true
    }

    override fun onPurchasesUpdated(billingResult: BillingResult, list: List<Purchase>?) {
        Log.d("onPurchasesUpdated", "code : ${billingResult.responseCode}")
        if (billingResult.responseCode == BillingClient.BillingResponseCode.OK) {
            if (list.isNullOrEmpty()) {
                querySubscriptionHistory()
            } else {
                for (purchase in list) {
                    if (purchase.purchaseState == Purchase.PurchaseState.PURCHASED && checkSubscriptionsId(
                            getSku(purchase.products)
                        )
                    ) {
                        try {
                            if (purchase.isAcknowledged) {
                                setSubscribed(purchase)
                                ioScope.launch {
                                    _appSubscribed.emit(true)
                                }
                            } else {
                                acknowledgedPurchase(purchase)
                            }
                        } catch (e: Exception) {
            android.util.Log.w("IkAdSdk", "Ignored exception", e)
        }
                        break
                    }
                }
                querySubscriptionHistory()
            }
        } else if (billingResult.responseCode == BillingClient.BillingResponseCode.USER_CANCELED) {
            querySubscriptionHistory()
        }
    }

    fun getSelectedSubscriptionId(selectedPlan: PLAN): String {
        return when (selectedPlan) {
            PLAN.WEEKLY -> {
                WEEKLY_SUBSCRIPTION_ID
            }

            PLAN.MONTHLY -> {
                MONTHLY_SUBSCRIPTION_ID
            }

            PLAN.YEARLY -> {
                YEARLY_SUBSCRIPTION_ID
            }

            else -> MONTHLY_SUBSCRIPTION_ID
        }
    }

    private fun checkSubscriptionsId(sku: String?): Boolean {
        when (sku) {
            WEEKLY_SUBSCRIPTION_ID, MONTHLY_SUBSCRIPTION_ID, YEARLY_SUBSCRIPTION_ID -> return true
        }
        return false
    }

    fun acknowledgedPurchase(purchase: Purchase) {
        if (isBillingClientDead) {
            return
        }
        val acknowledgePurchaseParams =
            AcknowledgePurchaseParams.newBuilder().setPurchaseToken(purchase.purchaseToken).build()
        subscriptionClient.acknowledgePurchase(acknowledgePurchaseParams) { billingResult: BillingResult ->
            if (billingResult.responseCode == BillingClient.BillingResponseCode.OK) {
                setSubscribed(purchase)
                ioScope.launch {
                    _appSubscribed.emit(true)
                }
            }
        }
    }

    fun fetchProductsListIfNull(context: Context) {
        initBilling(context)
        ioScope.launch {
//            setupConnection()
            if (_productListFlow.value.productsList.isEmpty()) {
                querySubscriptionProducts()
            } else {
                querySubscriptionHistory()
            }
        }
    }

    fun connectBilling() {
        ioScope.launch {
            setupConnection()
        }
    }

    private fun setupConnection() {
        try {
            if (!::subscriptionClient.isInitialized) {
                val context = requireContext()
                subscriptionClient = BillingClient.newBuilder(context).enablePendingPurchases(
                    PendingPurchasesParams.newBuilder().enableOneTimeProducts().build()
                ).setListener(this@SubscriptionHelper).enableAutoServiceReconnection().build()
            }
            if (!isBillingReady) {
                subscriptionClient.apply {
                    if (!this.isReady) {
                        this.startConnection(object : BillingClientStateListener {
                            override fun onBillingServiceDisconnected() {
                                isBillingReady = false
                            }

                            override fun onBillingSetupFinished(p0: BillingResult) {
                                if (p0.responseCode == BillingClient.BillingResponseCode.OK) {
                                    isBillingReady = true
                                    querySubscriptionProducts()
                                }
                            }
                        })
                    }
                }
            }
        } catch (e: Exception) {
            android.util.Log.w("IkAdSdk", "Ignored exception", e)
        }
    }

    fun viewUrlContent(url: String) {
        try {
            val context = requireContext()
            Intent().apply {
                action = Intent.ACTION_VIEW
                data = url.toUri()
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
                addCategory(Intent.CATEGORY_BROWSABLE)
            }.also {
                if (it.resolveActivity(context.packageManager) != null) {
                    context.startActivity(it)
                }
            }
        } catch (e: Exception) {
            android.util.Log.w("IkAdSdk", "Ignored exception", e)
        }
    }
}