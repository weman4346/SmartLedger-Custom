package com.smartledger.service

import com.smartledger.util.AiConfig
import org.junit.Assert.*
import org.junit.Test

class AiCategoryClassifierTest {
    private val names = listOf("购物", "AI与软件订阅", "其他")

    @Test fun disabledByDefault() {
        assertEquals(AiConfig(false, "https://api.openai.com/v1", "", "gpt-4o-mini"), AiConfig())
    }

    @Test fun sendsOnlyFiveFieldsAndEscapesBothJsonLayers() {
        val body = AiCategoryClassifier.buildRequestBody("A\"B\\C", "招商银行", 20.0, "USD", names, "m\"1")
        val data = """{"merchant":"A\"B\\C","paymentMethod":"招商银行","amount":20.0,"currency":"USD","candidateCategories":["购物","AI与软件订阅","其他"]}"""
        assertTrue(body.endsWith(""""content":${ChatJson.quote(data)}}]}"""))
        assertTrue(body.startsWith("""{"model":"m\"1","messages":["""))
        assertFalse(body.contains("notificationKey"))
        assertFalse(body.contains("rawSnippet"))
    }

    @Test fun dropsAccountLikeMerchantAndCardDetails() {
        for (merchant in listOf("账号123456", "6222 0000 1234 5678", "【银行】消费20元，余额80元", "尾号１２３４", "pay@example.com")) {
            val request = AiCategoryClassifier.buildRequestBody(merchant, "招商银行(5678)", 1.0, "CNY", names, "model")
            assertFalse(request.contains(merchant))
            assertFalse(request.contains("5678"))
        }
    }

    @Test fun neverTreatsAnAccountIdentifierAsTheMerchant() {
        val sms = parseSmsEvent("95559", "【交通银行】账号AliceABC支出35.50元，余额120元", 1000)!!
        assertNull(sms.merchant)
        val body = "你于12月7日支付了20元，商户号:ABCXYZ，商户名称:瑞幸咖啡"
        val pay = NotificationParser.parse("微信支付", body, "com.tencent.mm")!!
        assertNull(AutoCapture.classificationMerchant(pay.merchant, body))
        assertNull(AutoCapture.classificationMerchant(body, body))
        assertEquals("瑞幸咖啡", AutoCapture.classificationMerchant("瑞幸咖啡", "向瑞幸咖啡付款¥35.50"))
    }

    @Test fun acceptsOnlyHttpsOrExactLoopbackHttp() {
        listOf("https://api.openai.com/v1/", "https://host:8080", "http://localhost:11434/v1",
            "http://127.0.0.1", "HTTP://LOCALHOST").forEach {
            assertTrue(it, AiCategoryClassifier.isAllowedBaseUrl(it))
        }
        listOf("", "file:///v1", "http://api.openai.com", "http://localhost.example", "http://127.0.0.10",
            "http://localhost@host", "https://a@host", "http://localhost:66666", "https:/host",
            "https://host?token=1", "https://host/path#fragment", "http://localhost\\@example.org",
            "http://[::1]", "http://127.1", "http://localhost:0").forEach {
            assertFalse(it, AiCategoryClassifier.isAllowedBaseUrl(it))
        }
    }

    @Test fun parsesFirstChoiceWithWhitespaceAndEscapedUnicode() {
        val response = """{"id":"r","choices":[{"message":{"role":"assistant","content":" \u8d2d\u7269\n"},"index":0}],"usage":{"tokens":9}}"""
        assertEquals("购物", AiCategoryClassifier.parseCategoryResponse(response, names))
        val escaped = """{"choices":[{"message":{"content":"A\"B\\C"}}]}"""
        assertEquals("A\"B\\C", AiCategoryClassifier.parseCategoryResponse(escaped, setOf("A\"B\\C")))
    }

    @Test fun refusesMalformedUnknownAndOutOfScopeResponses() {
        val valid = """{"choices":[{"message":{"content":"购物"}}]}"""
        listOf("", "购物", "{}", """{"choices":[]}""", valid.dropLast(1), valid + "junk",
            valid.replace("购物", "建议购物"), valid.replace("购物", "餐饮"), valid.replace("购物", ""),
            valid.replace("购物", "\\x"), valid.replace("message", "delta"),
            """{"content":"购物","choices":[{"message":{"content":null}}]}""",
            """{"choices":[{"message":{"content":"未知"}},{"message":{"content":"购物"}}]}""",
            """{"error":{"message":"购物"}}""").forEach {
            assertNull(it, AiCategoryClassifier.parseCategoryResponse(it, names))
        }
    }
}
