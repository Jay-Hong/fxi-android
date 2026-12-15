package com.jay.fxi.data.alerts

/**
 * K3 (S10-37): the 달러선물 pair, the one source alert of the dollar tab, apart from [SourceAlertRowPolicy] so that the
 * exchanges' policy (and the free preview reaching it) carries no KRX pair. Pure, like [SourceAlertRowPolicy].
 */
internal object SourceAlertKrxPolicy {
    const val SOURCE = "krx"
    const val ASSET = "usd-krw-futures"

    /**
     * The five exchange pairs and the 달러선물 pair: adopted only from a settings GET sent, and a write only under, a use that
     * carries the session's KRX use (switch on and the latest snapshot admitting it).
     */
    val EXCHANGES_AND_KRX = SourceAlertRowPolicy(
        SourceAlertRowPolicy.EXCHANGES.sources(SourceAlertRowPolicy.SETTINGS_ASSET)
            .mapTo(mutableSetOf()) { it to SourceAlertRowPolicy.SETTINGS_ASSET } + (SOURCE to ASSET)
    )

    /** Whether ([source], [asset]) is exactly the 달러선물 pair. */
    fun isKrx(source: String, asset: String): Boolean = source == SOURCE && asset == ASSET

    /** The policy of a use that does ([krx]) or does not carry a KRX use. */
    fun forKrx(krx: Boolean): SourceAlertRowPolicy = if (krx) EXCHANGES_AND_KRX else SourceAlertRowPolicy.EXCHANGES
}
