package app.whispr.access

import android.text.InputType
import android.view.inputmethod.EditorInfo
import app.whispr.refine.FieldKind

/** What is known about a text field without looking at what is written in it. */
data class FieldFacts(
    val app: String,
    val inputType: Int = 0,
    val imeOptions: Int = 0,
    val password: Boolean = false,
    val multiLine: Boolean = false,
    val viewId: String = "",
    val hint: String = "",
)

/** Where the bubble may appear. */
object FieldPolicy {
    /** Null if dictation must stay out of this field, for whatever reason. */
    fun kind(f: FieldFacts, hiddenApps: Set<String>): FieldKind? {
        if (f.password || f.app in hiddenApps || isFinancial(f.app)) return null
        val variation = f.inputType and InputType.TYPE_MASK_VARIATION
        when (f.inputType and InputType.TYPE_MASK_CLASS) {
            InputType.TYPE_CLASS_NUMBER, InputType.TYPE_CLASS_PHONE, InputType.TYPE_CLASS_DATETIME -> return null
            InputType.TYPE_CLASS_TEXT -> when (variation) {
                InputType.TYPE_TEXT_VARIATION_PASSWORD, InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD, InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD -> return null
                InputType.TYPE_TEXT_VARIATION_URI, InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS, InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS -> return FieldKind.QUERY
            }
        }
        val name = words(f.viewId.substringAfterLast('/')) + words(f.hint)
        if (name.any { it in SECRETS } || SECRET_PHRASES.any { it in name.joinToString(" ") }) return null
        val action = f.imeOptions and EditorInfo.IME_MASK_ACTION
        if (action == EditorInfo.IME_ACTION_SEARCH || action == EditorInfo.IME_ACTION_GO || "search" in name) return FieldKind.QUERY
        val multi = f.multiLine || f.inputType and (InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_IME_MULTI_LINE) != 0
        return if (multi || f.inputType == 0) FieldKind.TEXT else FieldKind.SINGLE_LINE
    }

    fun isPrivate(imeOptions: Int) = imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING != 0

    /** Banks, wallets, brokers and payment apps: known ones by name, others by the words in their package name. */
    fun isFinancial(app: String): Boolean {
        val a = app.lowercase()
        if (FINANCIAL.any { a == it || a.startsWith("$it.") }) return true
        return a.split('.', '_', '-').any { part -> part in FINANCE_PARTS || part.endsWith("bank") || part.startsWith("bank") || FINANCE_STEMS.any { it in part } }
    }

    /** "cardNumber" and "card_number" alike. */
    private fun words(s: String) = s.replace(Regex("([a-z])([A-Z])"), "$1 $2").lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }

    private val SECRETS = setOf("password", "passwd", "pwd", "passcode", "passphrase", "pin", "mpin", "upin", "otp", "cvv", "cvc", "cvn", "ssn", "aadhaar", "aadhar", "iban", "पासवर्ड", "पिन", "ओटीपी")
    private val SECRET_PHRASES = listOf("card number", "account number", "security code", "verification code", "one time", "seed phrase", "recovery phrase", "private key", "upi id", "routing number", "sort code")

    private val FINANCE_PARTS = setOf("bank", "banking", "upi", "bhim", "wallet", "netbanking", "creditcard", "demat", "forex", "trading", "crypto", "finance", "fintech")
    private val FINANCE_STEMS = listOf("mobilebank", "netbank", "banking", "phonepe", "paytm", "paypal")
    private val FINANCIAL = setOf(
        // payments and wallets
        "com.google.android.apps.nbu.paisa.user", "com.google.android.apps.walletnfcrel", "com.phonepe.app", "net.one97.paytm", "in.org.npci.upiapp",
        "in.amazon.mshop.android.shopping.pay", "com.dreamplug.androidapp", "com.mobikwik_new", "com.freecharge.android", "com.samsung.android.spay", "com.samsung.android.spaylite",
        "com.paypal.android.p2pmobile", "com.venmo", "com.squareup.cash", "com.zellepay.zelle", "com.transferwise.android", "com.revolut.revolut", "com.westernunion.android.mtapp",
        // banks in India
        "com.sbi.sbifreedomplus", "com.sbi.lotusintouch", "com.sbi.upi", "com.snapwork.hdfc", "com.hdfcbank.android.now", "com.csam.icici.bank.imobile", "com.icicibank.pockets",
        "com.axis.mobile", "com.msf.kbank.mobile", "com.kotak811mobilebankingapp.instantsavingsupiscanandpayrecharge", "com.fss.pnbpsp", "com.pnb.onlite", "com.bankofbaroda.mconnect",
        "com.canarabank.mobility", "com.infrasofttech.indianbank", "com.infrasoft.uboi", "com.unionbankofindia.unionbank", "com.idfcfirstbank.optimus", "com.idbi.mpassbook",
        "com.yesbank", "com.indusind.indie", "com.rblbank.mobank", "com.fedmobile", "com.atomyes", "money.jupiter", "com.epifi.paisa", "com.niyo", "com.aubank.aupay",
        // brokers and money
        "com.zerodha.kite3", "com.nextbillion.groww", "in.upstox.pro", "com.msf.angelmobile", "com.robinhood.android", "com.coinbase.android", "com.binance.dev", "io.metamask", "com.wallet.crypto.trustapp",
        // banks elsewhere
        "com.chase.sig.android", "com.infonow.bofa", "com.wf.wellsfargomobile", "com.citi.citimobile", "com.konylabs.capitalone", "com.monzo.android", "com.starlingbank.android", "de.number26.android", "com.barclays.android.barclaysmobilebanking",
    )
}
