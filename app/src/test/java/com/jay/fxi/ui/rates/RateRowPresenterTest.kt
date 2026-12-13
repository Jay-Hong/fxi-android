package com.jay.fxi.ui.rates

import com.jay.fxi.domain.model.ExchangeRate
import com.jay.fxi.domain.model.FreeRate
import com.jay.fxi.domain.model.RateRowList
import com.jay.fxi.domain.model.RateRowPreference
import com.jay.fxi.domain.model.ScalePolicyCalculator
import com.jay.fxi.domain.model.SourceRate
import kotlinx.datetime.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The rate row contract, run over every domain that reaches it.
 *
 * S1.5's first DoD item asks that free and premium fixtures pass the *same* presenter test. Two
 * lists of the same type carrying the same numbers would pass that sentence and prove only that
 * the presenter is a function, so the axis here is the one that actually differs: `ExchangeRate`
 * (banks, both tabs) against `SourceRate` (exchanges, tether only), reaching the presenter through
 * their own projections rather than through hand-built quotes.
 */
class RateRowPresenterTest {

    private val at = Instant.parse("2026-09-08T04:30:00Z")

    private fun bank(code: String, value: Double, currency: String = "usd-krw") =
        ExchangeRate(currency = currency, bank = code, rate = value, timestamp = at)

    private fun exchange(code: String, value: Double) =
        SourceRate(source = code, asset = "usdt-krw", rate = value, timestamp = at)

    /** The tether snapshot the server actually sends: three headings, two assets. */
    private val tether = FreeRate.Grouped(
        primaryAsset = "usdt-krw",
        usdtKrw = listOf(
            exchange("upbit", 1402.0), exchange("bithumb", 1401.5), exchange("coinone", 1403.0),
            exchange("korbit", 1400.5), exchange("gopax", 1404.0)
        ),
        usdKrwBanks = listOf(bank("kb", 1399.0), bank("hana", 1398.4)),
        usdKrwReference = bank("investing", 1398.8)
    )

    private val freeFx = FreeRate.Flat(
        asset = "usd-krw",
        entries = listOf(
            bank("investing", 1398.8), bank("kb", 1399.0), bank("hana", 1398.4),
            bank("shinhan", 1399.2), bank("woori", 1398.9), bank("citi", 1401.6)
        )
    )

    /** The premium rate list is the same shape the free FX tab uses — one bank list for one asset. */
    private val premium = listOf(
        bank("investing", 1398.8), bank("kb", 1399.0), bank("hana", 1398.4),
        bank("shinhan", 1399.2), bank("woori", 1398.9), bank("ibk", 1399.4),
        bank("nh", 1399.1), bank("sc", 1398.6), bank("bs", 1401.9), bank("citi", 1401.6)
    ).asRateScale("은행별 환율", "usd-krw")

    private data class Case(val name: String, val scale: RateScale, val quotes: Int)

    private fun cases(): List<Case> {
        return listOf(
            // 씨티는 명부 기본값이 숨긴다 — 6행이 들어가 5행이 나온다.
            Case("무료 FX(달러)", freeFx.asRateScales().single(), 5),
            // 테더는 한 목록(S1.5-b4a, iOS a36682f) — investing·kb 는 기본 숨김이라 8행이 들어가 6행이 나온다.
            Case("무료 테더 — 한 목록", tether.asRateScales().single(), 6),
            // 유료 목록도 같은 명부를 지난다 — `BankPreferenceManager` v2 가 정하는 기본값이고,
            // 두 표면이 다른 은행 집합을 보이면 그게 갈라진 것이다. 10행이 들어가 9행이 나온다.
            Case("유료 은행 목록", premium, 9)
        )
    }

    // ---- the battery every case runs ----

    /**
     * Nothing is lost between the group and the row, and the server's order survives.
     *
     * The projection upstream may have left a code out — that is the roster's decision and it is
     * checked where the roster is. From the group onward every quote reaches a row in the order it
     * was handed over.
     */
    @Test
    fun noQuoteIsLostAfterTheRoster() {
        cases().forEach { case ->
            val views = RateRowPresenter.present(case.scale)
            assertEquals(case.name, case.quotes, views.sumOf { it.rows.size })
            assertEquals(
                "${case.name}: 서버 순서가 바뀌었다",
                case.scale.groups.map { g -> g.quotes.map { it.id } },
                views.map { v -> v.rows.map { it.id } }
            )
        }
    }

    /**
     * The reference is marked exactly once, in the group that contains it.
     *
     * A group measuring against a quote from another heading marks none of its own rows — the blue
     * border belongs to the row that *is* the reference, and that row is drawn under the other
     * heading. Asserting "one per group" instead is what this test said first, and the tether tab
     * failed it for the right reason.
     */
    @Test
    fun theReferenceIsMarkedOnceInTheGroupThatHoldsIt() {
        cases().forEach { case ->
            val views = RateRowPresenter.present(case.scale)
            case.scale.groups.zip(views).forEach { (group, view) ->
                val marked = view.rows.count { it.isReference }
                val expected = when {
                    view.rows.isEmpty() -> 0
                    group.reference is RateReference.External -> 0
                    else -> 1
                }
                assertEquals("${case.name} / ${view.title}", expected, marked)
            }
            // …and across the whole ruler, every row measured against something can find it.
            val ids = views.flatMap { it.rows }.map { it.id }
            case.scale.groups.forEach { group ->
                (group.reference as? RateReference.External)?.let {
                    assertTrue("${case.name}: 기준 행이 이 자 안에 없다", it.quote.id in ids)
                }
            }
        }
    }

    /** The reference row has no difference to itself, and everyone else does. */
    @Test
    fun theReferenceHasNoDifferenceAndTheOthersDo() {
        cases().forEach { case ->
            RateRowPresenter.present(case.scale).forEach { view ->
                view.rows.forEach { row ->
                    if (row.isReference) {
                        assertNull("${case.name} / ${row.id}", row.difference)
                    } else {
                        assertNotNull("${case.name} / ${row.id}", row.difference)
                    }
                }
            }
        }
    }

    /**
     * The difference is what the two printed numbers imply.
     *
     * Subtracting the raw values and rounding afterwards puts a third number on screen that neither
     * of the other two accounts for — 1399.004 beside 1398.4 prints 1399.00 and 1398.40 but would
     * report +0.604.
     */
    @Test
    fun theDifferenceIsBetweenThePrintedNumbers() {
        cases().forEach { case ->
            val views = RateRowPresenter.present(case.scale)
            val byId = views.flatMap { it.rows }.associateBy { it.id }
            case.scale.groups.forEach { group ->
                val reference = when (val r = group.reference) {
                    is RateReference.External -> r.quote
                    RateReference.FirstRow -> group.quotes.firstOrNull()
                } ?: return@forEach
                group.quotes.filter { it.id != reference.id }.forEach { quote ->
                    val expected = RateDisplay.quantized(quote.value) - RateDisplay.quantized(reference.value)
                    assertEquals("${case.name} / ${quote.id}", expected, byId.getValue(quote.id).difference!!, 1e-9)
                }
            }
        }
    }

    /**
     * One scale is one domain, and it is the scale policy's — clipped, not raw.
     *
     * A raw domain lets one outlier squash everyone else into the minimum bar, which is the whole
     * reason `ScalePolicy` exists; a per-group domain would draw the same 1399원 at two lengths.
     */
    @Test
    fun oneScaleIsOneClippedDomain() {
        cases().forEach { case ->
            val views = RateRowPresenter.present(case.scale)
            val expected = ScalePolicyCalculator
                .computeValues(case.scale.groups.flatMap { g -> g.quotes.map { it.value } })
                .displayRange
            assertEquals("${case.name}: 스케일이 갈렸다", 1, views.map { it.domain }.distinct().size)
            assertEquals("${case.name}", expected?.first, views.first().domain?.start)
            assertEquals("${case.name}", expected?.second, views.first().domain?.endInclusive)
        }
    }

    /** Every drawn value is inside the domain's reach, so no bar is placed by clamping alone. */
    @Test
    fun everyValueIsPlaceableInItsDomain() {
        cases().forEach { case ->
            RateRowPresenter.present(case.scale).forEach { view ->
                val domain = view.domain ?: return@forEach
                view.rows.forEach { row ->
                    val width = RateBarWidth.of(
                        row.value, domain.start, domain.endInclusive,
                        available = 300f, minBar = 60f, diffMin = 55f
                    )
                    assertTrue("${case.name} / ${row.id}: 폭 $width", width.isFinite() && width >= 60f)
                }
            }
        }
    }

    // ---- what is specific to one shape ----

    /**
     * A code with no display name keeps the code, and keeps its row.
     *
     * The sanitizer decides what may be shown; by the time a quote is here, dropping it would take
     * a real number off the screen with nothing left to notice the loss by. A source this app has
     * not been taught about is not the same thing as a source the user turned off.
     */
    @Test
    fun anUnknownCodeKeepsItsRowAndItsName() {
        val withStranger = FreeRate.Flat("usd-krw", listOf(bank("kb", 1399.0), bank("nonghyup2", 1400.0)))
        val rows = RateRowPresenter.present(withStranger.asRateScales().single()).single().rows
        assertEquals(listOf("kb", "nonghyup2"), rows.map { it.id })
        assertEquals("nonghyup2", rows.last().label)
    }

    /**
     * Citi is the one code a flat list leaves out — drawn and edited alike, whatever the user once stored (S10-30, iOS
     * `Bank.displayCases`). A stored "show everything" brings it back neither to the rows nor to the sheet, and a code this app
     * has not been taught about still keeps its row beside it.
     */
    @Test
    fun citiIsLeftOutOfAFlatListEvenWhenStoredAsShown() {
        val flat = FreeRate.Flat("usd-krw", listOf(bank("kb", 1399.0), bank("citi", 1398.0), bank("nonghyup2", 1400.0)))
        val showEverything = mapOf(RateRowList.FX_BANKS to RateRowPreference(hidden = emptySet()))
        val rows = RateRowPresenter.present(flat.asRateScales(showEverything).single()).single().rows
        assertEquals(listOf("kb", "nonghyup2"), rows.map { it.id })
        assertEquals(listOf("kb", "nonghyup2"), flat.editableRosters().getValue(RateRowList.FX_BANKS).map { it.id })
    }

    /**
     * Two rows with one code is refused, not silently merged.
     *
     * The roster speaks about codes, so mapping its answer back onto rows picks one row for both
     * and the other quote disappears — measured, kb=1399 beside kb=1401 came out as kb=1401 twice,
     * moving the reference and the domain with it. The sanitizer claims the first `(source, asset)`
     * and refuses the rest, so this cannot arrive from the wire; it is the caller that skipped the
     * sanitizer this protects against. Found by review.
     */
    @Test
    fun twoRowsSharingOneCodeAreRefused() {
        val duplicated = FreeRate.Flat(
            "usd-krw",
            listOf(bank("kb", 1399.0), bank("kb", 1401.0), bank("hana", 1400.0))
        )
        val thrown = runCatching { duplicated.asRateScales() }.exceptionOrNull()
        assertTrue("중복 코드가 통과했다: $thrown", thrown is IllegalArgumentException)
    }

    /**
     * Each list consults the roster named for it, and no other.
     *
     * Synthetic, as before: the sanitizer keeps Citi out of the tether list. The FX roster hides Citi and the tether roster does
     * not, so a tether list drawn through the FX roster would lose it here; and the tether roster hides investing and kb, which the
     * FX roster would show.
     */
    @Test
    fun eachListConsultsItsOwnRoster() {
        val citiInTether = FreeRate.Grouped(
            primaryAsset = "usdt-krw",
            usdtKrw = listOf(exchange("upbit", 1402.0), SourceRate("citi", "usdt-krw", 1403.0, at)),
            usdKrwBanks = listOf(bank("hana", 1398.4), bank("kb", 1399.0)),
            usdKrwReference = bank("investing", 1398.8)
        )
        assertEquals(
            "테더 목록이 FX 명부를 봤다",
            listOf("hana", "upbit", "citi"),
            RateRowPresenter.present(citiInTether.asRateScales().single()).single().rows.map { it.id }
        )
    }

    /**
     * S10-30 (iOS `Bank.displayCases`): the flat projection leaves Citi out — of the rows and of the sheet's roster.
     *
     * Naming the layer matters: the sanitizer admits Citi on purpose (`RateSourceSets.FX_RATE_SOURCES`, kept for the
     * last-known store), so if it ever comes back on screen this test says which layer let it. A stored choice to show it is
     * [citiIsLeftOutOfAFlatListEvenWhenStoredAsShown].
     */
    @Test
    fun flatProjectionExcludesCitiAndKeepsTheOtherBanksInArrivalOrder() {
        val fx = RateRowPresenter.present(freeFx.asRateScales().single()).single()
        assertTrue("씨티가 보인다", fx.rows.none { it.id == "citi" })
        assertEquals(
            "순서 설정 명단이 막대와 다르다",
            fx.rows.map { it.id },
            freeFx.editableRosters().getValue(RateRowList.FX_BANKS).map { it.id }
        )
        // Everything else the payload carried is still there, in the order it arrived.
        assertEquals(
            listOf("investing", "kb", "hana", "shinhan", "woori"),
            fx.rows.map { it.id }
        )
    }

    /**
     * Where rounding and identity actually bite. Both cases were mutation survivors first.
     *
     * 1399.004 and 1398.996 both print `1399.00`, so the column between them must say `+0.00` —
     * rounding the difference instead of differencing the rounded values reports `-0.01` for two
     * rows the screen says are equal. And two rows really can carry the identical Double, so the
     * reference border has to follow the source code rather than the number: marking by value
     * would put the border on both.
     */
    @Test
    fun roundingAndIdentityAreDecidedOnThePrintedNumberAndTheCode() {
        val twins = FreeRate.Flat(
            "usd-krw",
            listOf(bank("kb", 1399.004), bank("hana", 1398.996), bank("shinhan", 1399.004))
        )
        val rows = RateRowPresenter.present(twins.asRateScales().single()).single().rows
        assertEquals(listOf("1399.00", "1399.00", "1399.00"), rows.map { RateDisplay.format(it.value) })

        assertEquals("같은 숫자를 인쇄한 두 행의 차이가 0 이 아니다", 0.0, rows[1].difference!!, 1e-9)
        assertEquals(0.0, rows[2].difference!!, 1e-9)
        assertEquals("기준 표식이 값을 따라갔다", listOf(true, false, false), rows.map { it.isReference })
    }

    /** Empty in, empty out — a group with no quotes is not a crash and not an invented row. */
    @Test
    fun anEmptyGroupProducesNoRowsAndNoDomain() {
        val empty = RateScale(listOf(RateQuoteGroup("빈 섹션", "usd-krw", emptyList())))
        val view = RateRowPresenter.present(empty).single()
        assertTrue(view.rows.isEmpty())
        assertNull(view.domain)
    }

    /**
     * A projection checks the asset it declares. Found by review, not by a fixture.
     *
     * Past the projection a quote has only a number, so a JPY row folded into a USD group would be
     * drawn on the won scale and reported about 450원 below it with nothing left to catch it. The
     * free sanitizer already refuses the mismatch; this keeps it true for callers that do not come
     * through the sanitizer, which is every premium caller.
     */
    @Test
    fun aProjectionRefusesQuotesThatAreNotTheAssetItDeclares() {
        val mixed = listOf(bank("kb", 1400.0), bank("hana", 950.0, currency = "jpy-krw"))
        val thrown = runCatching { mixed.asRateScale("은행별 환율", "usd-krw") }.exceptionOrNull()
        assertTrue("자산이 섞인 목록이 통과했다: $thrown", thrown is IllegalArgumentException)

        val mixedSources = FreeRate.Grouped(
            primaryAsset = "usdt-krw",
            usdtKrw = listOf(exchange("upbit", 1402.0), SourceRate("bithumb", "usd-krw", 1399.0, at)),
            usdKrwBanks = emptyList(),
            usdKrwReference = null
        )
        assertTrue(
            "거래소 목록의 자산 혼합이 통과했다",
            runCatching { mixedSources.asRateScales() }.exceptionOrNull() is IllegalArgumentException
        )
    }

    /**
     * A namesake in the referring group is not the reference.
     *
     * Two sections can carry the same source code — the tether tab's banks and its reference
     * section both quote USD/KRW. Marking by code alone put the border on the namesake *and* on the
     * real reference, and robbed the namesake of the difference it should show. Found by review.
     */
    @Test
    fun aRowSharingTheReferencesCodeIsStillMeasuredAgainstIt() {
        val referenceQuote = RateQuote("kb", "국민은행", 1400.0, at)
        val scale = RateScale(
            listOf(
                RateQuoteGroup(
                    "은행 USD/KRW", "usd-krw",
                    listOf(RateQuote("kb", "국민은행", 1401.0, at)),
                    RateReference.External(referenceQuote)
                ),
                RateQuoteGroup("기준 USD/KRW", "usd-krw", listOf(referenceQuote))
            )
        )
        val views = RateRowPresenter.present(scale)
        val namesake = views[0].rows.single()
        assertTrue("동명이인에게 기준 표식이 붙었다", !namesake.isReference)
        assertEquals(1.0, namesake.difference!!, 1e-9)
        assertTrue(views[1].rows.single().isReference)
    }

    /** An external reference has to be one of this ruler's own rows, or the domain never saw it. */
    @Test
    fun anExternalReferenceMustBeDrawnOnTheSameScale() {
        val elsewhere = RateQuote("investing", "인베스팅", 1398.8, at)
        val orphaned = RateScale(
            listOf(
                RateQuoteGroup(
                    "은행 USD/KRW", "usd-krw",
                    listOf(RateQuote("kb", "국민은행", 1399.0, at)),
                    RateReference.External(elsewhere)
                )
            )
        )
        val thrown = runCatching { RateRowPresenter.present(orphaned) }.exceptionOrNull()
        assertTrue("이 자에 없는 기준이 통과했다: $thrown", thrown is IllegalArgumentException)
    }

    /** Two assets under one ruler is a programming error, not a rounding one. */
    @Test
    fun oneScaleRefusesTwoAssets() {
        val mixed = RateScale(
            listOf(
                RateQuoteGroup("거래소", "usdt-krw", listOf(RateQuote("upbit", "업비트", 1402.0, at))),
                RateQuoteGroup("은행", "usd-krw", listOf(RateQuote("kb", "국민은행", 1399.0, at)))
            )
        )
        val thrown = runCatching { RateRowPresenter.present(mixed) }.exceptionOrNull()
        assertTrue("자산 혼합이 통과했다: $thrown", thrown is IllegalArgumentException)
    }

    /**
     * The presenter stays off the platform. Checked by reading it, not by asserting it in prose.
     *
     * S1.5's DoD says the presenter must not depend on runtime or network. A comment saying so goes
     * stale the first time somebody reaches for a `Context`; the import list cannot.
     *
     * The row composable lives one directory down in `ui.rates.view`, and this scan does not
     * recurse — so it stays off this list *and* is banned from being imported back up, which the
     * directory boundary on its own would not prevent. What the scan cannot see is an indirect
     * dependency or a fully-qualified reference; it is a fence, not a proof.
     */
    @Test
    fun thePresenterImportsNothingFromThePlatformOrItsOwnView() {
        val root = File("src/main/java/com/jay/fxi/ui/rates")
        val sources = root.listFiles { f: File -> f.name.endsWith(".kt") }?.toList().orEmpty()
        assertTrue("presenter 소스를 못 찾았다: ${root.absolutePath}", sources.size >= 5)
        val banned = listOf(
            "import android.", "import androidx.", "import io.ktor", "import retrofit",
            "com.jay.fxi.ui.rates.view"
        )
        sources.forEach { file ->
            val offending = file.readLines().filter { line -> banned.any { it in line } }
            assertEquals("${file.name} 이 플랫폼이나 자기 뷰를 끌어들였다: $offending", emptyList<String>(), offending)
        }
    }
}
