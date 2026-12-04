package com.bikefit.ai.billing

/**
 * Заглушка монетизации для РФ (RuStore Pay / СБП / ключи активации).
 * В продакшене здесь будет вызов RuStore Billing SDK или проверка ключа через сервер.
 */
class BillingManager {

    private var premiumUnlocked: Boolean = false
    private var trialUsed: Boolean = false

    fun isPremiumUnlocked(): Boolean = premiumUnlocked

    fun isTrialAvailable(): Boolean = !premiumUnlocked && !trialUsed

    /** Бесплатный пробный видеоанализ — только по колену. */
    fun useTrialAnalysis() {
        if (isTrialAvailable()) trialUsed = true
    }

    /** Тестовый режим: полный доступ без ограничений (отключаем платный режим). */
    fun enableFullAccessForTesting() {
        premiumUnlocked = true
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
