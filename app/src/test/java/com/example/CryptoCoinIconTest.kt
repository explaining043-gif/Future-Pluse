package com.example

import com.example.ui.components.buildCryptoIconFallbackUrls
import com.example.ui.components.extractBaseCoinSymbol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CryptoCoinIconTest {

    @Test
    fun extractBaseCoinSymbol_stripsQuoteCurrenciesAndNumericPrefixes() {
        assertEquals("BTC", extractBaseCoinSymbol("BTCUSDT"))
        assertEquals("ETH", extractBaseCoinSymbol("ETHUSDC"))
        assertEquals("BNB", extractBaseCoinSymbol("BNBBUSD"))
        assertEquals("PEPE", extractBaseCoinSymbol("1000PEPEUSDT"))
        assertEquals("MOG", extractBaseCoinSymbol("1000000MOGUSDT"))
        assertEquals("SHIB", extractBaseCoinSymbol("1000SHIB"))
        assertEquals("MOG", extractBaseCoinSymbol("1000000MOG"))
        assertEquals("1INCH", extractBaseCoinSymbol("1INCHUSDT"))
        assertEquals("SOL", extractBaseCoinSymbol("  solusdt "))
    }

    @Test
    fun buildCryptoIconFallbackUrls_ordersBinanceCoinCapAndSpothq() {
        assertEquals(
            listOf(
                "https://bin.bnbstatic.com/static/assets/logos/BTC.png",
                "https://assets.coincap.io/assets/icons/btc@2x.png",
                "https://cdn.jsdelivr.net/gh/spothq/cryptocurrency-icons@master/128/color/btc.png",
                "https://raw.githubusercontent.com/spothq/cryptocurrency-icons/master/128/color/btc.png"
            ),
            buildCryptoIconFallbackUrls("BTCUSDT")
        )
        assertEquals(
            listOf(
                "https://bin.bnbstatic.com/static/assets/logos/MOG.png",
                "https://assets.coincap.io/assets/icons/mog@2x.png",
                "https://cdn.jsdelivr.net/gh/spothq/cryptocurrency-icons@master/128/color/mog.png",
                "https://raw.githubusercontent.com/spothq/cryptocurrency-icons/master/128/color/mog.png"
            ),
            buildCryptoIconFallbackUrls("1000000MOGUSDT")
        )
        assertTrue(buildCryptoIconFallbackUrls("   ").isEmpty())
    }
}
