package com.bikefit.ai.billing

import com.bikefit.ai.BuildConfig

/**
 * Абстракция магазина приложений. Позволяет не зависеть от Google Play Billing,
 * который недоступен в РФ, и подключить RuStore Pay без изменения экранов.
 */
interface StoreBillingAdapter {
    /** Готов ли кабинет магазина к приёму платежей. */
    val isAvailable: Boolean

    fun initialize(appId: String)

    fun loadProducts(productIds: List<String>): List<String>

    fun purchase(productId: String): Boolean
}

/**
 * Заготовка адаптера RuStore Pay.
 * TODO: после создания кабинета подключить ru.rustore.sdk.billingclient
 * и включить IS_RUSTORE_BILLING_ENABLED = true.
 */
internal class RuStoreBillingAdapter : StoreBillingAdapter {
    override val isAvailable: Boolean
        get() = BillingManager.IS_RUSTORE_BILLING_ENABLED

    override fun initialize(appId: String) {
        // TODO: RuStoreBillingClient.newBuilder(appId).build() + проверка доступности платежей.
    }

    override fun loadProducts(productIds: List<String>): List<String> {
        // TODO: запрос продуктов RuStore (асинхронно, без блокировки UI).
        return emptyList()
    }

    override fun purchase(productId: String): Boolean {
        // TODO: вызов покупки RuStore и обработка результата.
        return false
    }
}

/**
 * Универсальная монетизация: RuStore Pay / СБП / ключи активации.
 * Никаких обращений к Google Play Billing при создании и инициализации.
 */
class BillingManager(
    private val store: StoreBillingAdapter = RuStoreBillingAdapter()
) {

    companion object {
        /** TODO: заменить на реальный appId из консоли RuStore. */
        const val RUSTORE_CONSOLE_APP_ID = ""

        /** TODO: подтвердить ID товара в RuStore Console. */
        const val PRODUCT_ID_PRO = "bikefit_pro"

        /** Пока кабинет RuStore не подключён, платные функции не блокируются. */
        const val IS_RUSTORE_BILLING_ENABLED = false
    }

    private var premiumUnlocked: Boolean = false
    private var trialUsed: Boolean = false
    private var debugFullAccess: Boolean = BuildConfig.DEBUG

    init {
        // Не блокируем загрузку: инициализация магазина без запроса цены/сети.
        if (store.isAvailable && !BuildConfig.DEBUG) {
            store.initialize(RUSTORE_CONSOLE_APP_ID)
            store.loadProducts(listOf(PRODUCT_ID_PRO))
            // TODO: восстановление уже купленных покупок RuStore.
        }
    }

    fun isPremiumUnlocked(): Boolean {
        if (BuildConfig.DEBUG) return premiumUnlocked || debugFullAccess
        // Без настроенного RuStore функции открыты — вместо ошибки Google показывается
        // корректное состояние «магазин не подключён», пользователь не блокируется.
        return premiumUnlocked || !store.isAvailable
    }

    fun isTrialAvailable(): Boolean = !isPremiumUnlocked() && !trialUsed

    /** Бесплатный пробный видеоанализ — только по колену. */
    fun useTrialAnalysis() {
        if (isTrialAvailable()) trialUsed = true
    }

    /** DEBUG-тумблер для тестеров debug-сборки. В release не влияет на доступ. */
    fun setDebugFullAccess(enabled: Boolean) {
        if (!BuildConfig.DEBUG) return
        debugFullAccess = enabled
    }

    /** Покупка Pro через подключённый магазин. */
    fun purchasePro(): Boolean {
        if (!store.isAvailable) return true
        return store.purchase(PRODUCT_ID_PRO)
    }

    /**
     * Активация ключа (промокод / лицензия).
     * Формат заглушки: BIKEFIT-XXXX-XXXX.
     */
    fun activateKey(key: String): Boolean {
        val valid = key.trim().startsWith("BIKEFIT-") && key.trim().length >= 16
        if (valid) premiumUnlocked = true
        return valid
    }
}
