package app.bolipi.access

import android.text.InputType
import android.view.inputmethod.EditorInfo
import app.bolipi.refine.FieldKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FieldPolicyTest {
    private val text = InputType.TYPE_CLASS_TEXT
    private fun kind(f: FieldFacts, vararg hidden: String) = FieldPolicy.kind(f, hidden.toSet())
    private val chat = FieldFacts("com.whatsapp", text or InputType.TYPE_TEXT_FLAG_MULTI_LINE)

    @Test fun ordinaryFields() {
        assertEquals(FieldKind.TEXT, kind(chat))
        assertEquals(FieldKind.SINGLE_LINE, kind(FieldFacts("com.x", text)))
        assertEquals(FieldKind.TEXT, kind(FieldFacts("com.android.chrome"))) // web pages often say nothing
        assertEquals(FieldKind.QUERY, kind(FieldFacts("com.x", text, EditorInfo.IME_ACTION_SEARCH)))
        assertEquals(FieldKind.QUERY, kind(FieldFacts("com.android.chrome", text or InputType.TYPE_TEXT_VARIATION_URI)))
    }

    @Test fun secretsAndNumbers() {
        assertNull(kind(chat.copy(password = true)))
        for (v in listOf(InputType.TYPE_TEXT_VARIATION_PASSWORD, InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD, InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD)) assertNull(kind(FieldFacts("com.x", text or v)))
        for (c in listOf(InputType.TYPE_CLASS_NUMBER, InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD, InputType.TYPE_CLASS_PHONE, InputType.TYPE_CLASS_DATETIME)) assertNull(kind(FieldFacts("com.x", c)))
        for (id in listOf("com.x:id/otpInput", "com.x:id/enter_pin", "com.x:id/cardNumber")) assertNull(id, kind(chat.copy(viewId = id)))
        for (h in listOf("Enter OTP", "CVV", "UPI ID", "Verification code")) assertNull(h, kind(chat.copy(hint = h)))
        for (h in listOf("Type a message", "Pinned note", "Opinion", "Spin the wheel")) assertEquals(h, FieldKind.TEXT, kind(chat.copy(hint = h)))
    }

    @Test fun moneyApps() {
        for (a in listOf("com.phonepe.app", "net.one97.paytm", "com.google.android.apps.nbu.paisa.user", "com.csam.icici.bank.imobile", "com.sbi.lotusintouch", "org.example.mybank", "in.example.netbanking", "com.bankofbaroda.mconnect", "com.zerodha.kite3")) assertTrue(a, FieldPolicy.isFinancial(a))
        for (a in listOf("com.whatsapp", "org.telegram.messenger", "com.instagram.android", "com.android.chrome", "com.google.android.gm", "com.google.android.keep", "app.bolipi")) assertFalse(a, FieldPolicy.isFinancial(a))
        assertNull(kind(chat.copy(app = "com.phonepe.app")))
        assertNull(kind(chat, "com.whatsapp"))
    }
}
