package com.jay.fxi.subscription

import com.jay.fxi.PostS6ApprovedDelta
import com.jay.fxi.data.entitlements.control.SealSourceTripwire
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * RC acceptance scope r2, pre-merge test 2: the app opens a new purchase from one place only — the purchase button's
 * click, through the Paywall's submitted transaction — so a restored screen, an effect, a worker or a retry cannot start
 * one again. [RevenueCatIdentityTest] counts the submitted SDK callbacks; this fixes where the one purchase call sits, so a
 * call moved to a start path is caught even when the count stays at one. Restore, receipt sync and the Root's saved
 * Paywall visibility are told apart from it.
 *
 * Raw-source trip-wires over every source set compiled into an app, not a Kotlin parser: comments are dropped and
 * literals emptied, and a site is named by its innermost named function and the lines of the brackets between that
 * function's body and it, innermost first. Names are searched with literals kept, so a reference cannot hide in a template.
 * A trip-wire cannot see how a lambda is consumed once it closes, so the three files that own the click, the request and
 * the submission are also pinned by hash: any change to them is reviewed against this contract again.
 */
class PurchaseSubmissionStructureLockTest {
    private val paywall = "main/java/com/jay/fxi/ui/subscription/PaywallScreen.kt"
    private val manager = "main/java/com/jay/fxi/subscription/SubscriptionManager.kt"
    private val root = "main/java/com/jay/fxi/ui/screen/RootScreen.kt"

    private val source: Map<String, String> = run {
        val src = SealSourceTripwire.locate(File(checkNotNull(System.getProperty("user.dir"))))
        src.listFiles().orEmpty().filter { it.isDirectory && !it.name.startsWith("test") && !it.name.startsWith("androidTest") }
            .flatMap { set -> listOf(File(set, "java"), File(set, "kotlin")) }.filter { it.isDirectory }
            .flatMap { dir -> dir.walkTopDown().filter { it.isFile && it.extension in setOf("kt", "java") }.toList() }
            .associate { it.relativeTo(src).invariantSeparatorsPath to it.readText() }
            .also { check(listOf(paywall, manager, root).all(it::containsKey)) { "premise: the sources were read" } }
    }

    private val product = source.mapValues { (_, text) -> PostS6ApprovedDelta.codeWithoutLiterals(text) }
    private val codeAndStrings = source.mapValues { (path, text) ->
        if (path.endsWith(".java")) {
            Regex("""\\u+[0-9a-fA-F]{4}""").replace(text) { it.value.takeLast(4).toInt(16).toChar().toString() }
        } else {
            PostS6ApprovedDelta.codeAndStrings(text)
        }
    }
    private val purchaseReference = Regex(
        """\b(?:purchase|purchaseWith\w*|purchase(?:Package|Product|StoreProduct|SubscriptionOption)\w*|awaitPurchase\w*|launchBillingFlow)\b"""
    )

    /** RevenueCat's and Play Billing's calls that open a new purchase. */
    private val newPurchase = Regex(
        """\.\s*(?:purchase|purchaseWith\w*|purchasePackage|purchaseProduct|purchaseStoreProduct|purchaseSubscriptionOption)\s*\(""" +
            """|\bawaitPurchase\w*\s*\(|\blaunchBillingFlow\s*\("""
    )

    private fun close(code: String, open: Int): Int {
        var depth = 0
        for (i in open until code.length) when (code[i]) {
            '(', '{', '[' -> depth++
            ')', '}', ']' -> if (--depth == 0) return i
        }
        error("unclosed bracket at $open")
    }

    /** Every named function with a block body: its name and the range from its body's `{` to the matching `}`. */
    private fun bodies(code: String): List<Triple<String, Int, Int>> =
        Regex("""\bfun\s+(?:<[^>]*>\s*)?(?:[\w.]+\.)?(\w+)\s*\(""").findAll(code).mapNotNull { m ->
            var j = close(code, m.range.last) + 1
            while (j < code.length && code[j] !in "{=};") j++
            if (j < code.length && code[j] == '{') Triple(m.groupValues[1], j, close(code, j)) else null
        }.toList()

    private fun line(code: String, at: Int): String {
        val start = code.lastIndexOf('\n', at - 1) + 1
        val end = code.indexOf('\n', at).let { if (it < 0) code.length else it }
        return code.substring(start, end).trim().replace(Regex("""\s+"""), " ")
    }

    private fun opening(code: String, close: Int): Int {
        var depth = 0
        for (i in close downTo 0) when (code[i]) {
            ')', '}', ']' -> depth++
            '(', '{', '[' -> if (--depth == 0) return i
        }
        error("unopened bracket at $close")
    }

    /** An opener's line; a trailing lambda after a call that spans lines is named by the call's first line. */
    private fun label(code: String, at: Int): String {
        var j = at - 1
        while (j >= 0 && code[j].isWhitespace()) j--
        if (code[at] != '{' || j < 0 || code[j] != ')') return line(code, at)
        val call = opening(code, j)
        return if (code.lastIndexOf('\n', call) == code.lastIndexOf('\n', at)) line(code, at) else line(code, call) + " ) {"
    }

    /** Where each match of [pattern] in [path] sits: its innermost named function, and the bracket lines inside it, innermost first. */
    private fun sites(path: String, pattern: Regex): List<Pair<String, List<String>>> {
        val code = product.getValue(path)
        val bodies = bodies(code)
        return pattern.findAll(code).map { m ->
            val at = m.range.first
            val owner = bodies.filter { (_, open, end) -> at in open..end }.maxBy { it.second }
            val open = ArrayDeque<Int>()
            for (i in owner.second + 1 until at) when (code[i]) {
                '(', '{', '[' -> open.addLast(i)
                ')', '}', ']' -> open.removeLast()
            }
            owner.first to open.reversed().map { label(code, it) }
        }.toList()
    }

    private fun naming(symbol: String) = codeAndStrings.filterValues { Regex("""\b$symbol\b""").containsMatchIn(it) }.keys

    @Test fun aNewPurchaseIsOpenedFromOnePlaceInTheProduct() {
        assertEquals("premise: the product and only the product is read", setOf(false),
            product.keys.map { it.startsWith("test") || it.startsWith("androidTest") }.toSet())
        assertEquals("one call opens a new purchase in every source set compiled into an app", mapOf(paywall to 1),
            product.mapValues { (_, code) -> newPurchase.findAll(code).count() }.filterValues { it > 0 })
        assertEquals("no extra SDK purchase reference, even in an alias, callable reference or template", mapOf(paywall to 1),
            codeAndStrings.mapValues { (_, code) -> purchaseReference.findAll(code).count() }.filterValues { it > 0 })
        assertEquals("its parameters are built for it alone", mapOf(paywall to 1),
            product.mapValues { (_, code) -> Regex("""\bPurchaseParams\s*\.\s*Builder\s*\(""").findAll(code).count() }
                .filterValues { it > 0 })
    }

    @Test fun theOnePurchaseIsSubmittedByThePurchaseButtonsClickAndNothingElse() {
        val outer = OUTER
        assertEquals(listOf("PaywallScreen" to listOf("transactions.submit { completed ->", "onPurchase = {", "PurchaseButton(") + outer),
            sites(paywall, newPurchase))
        assertEquals("the button is drawn once, there", listOf("PaywallScreen" to outer),
            sites(paywall, Regex("""(?<!fun )\bPurchaseButton\s*\(""")))
        assertEquals("the button hands the callback to its click alone", listOf("PurchaseButton" to listOf("Button(")),
            sites(paywall, Regex("""\bonClick\s*=\s*onPurchase\b""")))
        assertEquals("the callback is passed, declared and clicked; nothing calls it",
            listOf("onPurchase = {", "onPurchase: () -> Unit", "onClick = onPurchase,"),
            product.getValue(paywall).lines().map { it.trim() }.filter { Regex("""\bonPurchase\b""").containsMatchIn(it) })
        assertEquals(setOf(paywall), naming("onPurchase"))
    }

    @Test fun transactionsAreRememberedPerScreenAndNeverSavedOrReplayed() {
        val identity = "main/java/com/jay/fxi/subscription/RevenueCatIdentity.kt"
        val reviewed = mapOf(
            paywall to "e0ef94fb2496652b49a0dd533fdf8aa97f9b3520a87b2934b431677fef229591",
            manager to "d3e25022f67ee10b08b78b81a1707d172974d76434b5bf1057f16e27f659485a",
            identity to "a5928b0afbceec41dd421564c88fe61ff3c5a4435993bc2a605d23fc34bc76df"
        )
        assertEquals("review the click, request and submit owners when their code changes", reviewed,
            reviewed.keys.associateWith { PostS6ApprovedDelta.sha(source.getValue(it).toByteArray()) })
        assertEquals("one screen-scoped instance, remembered and not saved", listOf("PaywallScreen" to listOf(
            "val transactions = remember(subscriptionManager, coroutineScope) {"
        )), sites(paywall, Regex("""(?<!class )\bPaywallTransactions\s*\(""")))
        assertEquals("submitted from the two buttons only", listOf(
            "PaywallScreen" to listOf("onPurchase = {", "PurchaseButton(") + OUTER,
            "PaywallScreen" to listOf("onRestore = {", "RestoreButton(") + OUTER
        ), sites(paywall, Regex("""\btransactions\s*\.\s*submit\b""")))
        assertEquals("a request is captured at submission and by the receipt sync, nowhere else",
            listOf("submit", "forceSyncPurchases"),
            sites(paywall, Regex("""\btransactionRequest\s*\(""")).map { it.first } +
                sites(manager, Regex("""(?<!fun )\btransactionRequest\s*\(""")).map { it.first })
        assertEquals("no other file names a transaction, its request, its binding or the Paywall's submitter", mapOf(
            "TransactionRequest" to setOf(manager),
            "TransactionBinding" to setOf(manager),
            "PaywallTransactions" to setOf(paywall),
            "transactionRequest" to setOf(manager, paywall),
            "submitTransaction" to setOf(manager, paywall)
        ), listOf("TransactionRequest", "TransactionBinding", "PaywallTransactions", "transactionRequest", "submitTransaction")
            .associateWith { naming(it) })
        assertEquals("the Paywall saves nothing across recreation", emptyList<String>(),
            product.getValue(paywall).lines().filter { "rememberSaveable" in it || "SavedStateHandle" in it })
        assertEquals("the Root saves the Paywall's visibility, a Boolean, and nothing of a transaction",
            listOf("var showPaywall by rememberSaveable { mutableStateOf(false) }"),
            product.getValue(root).lines().map { it.trim() }.filter { "showPaywall" in it && "rememberSaveable" in it })
    }

    @Test fun restoreAndReceiptSyncAreTheirOwnPathsAndOpenNoPurchase() {
        assertEquals(listOf("PaywallScreen" to listOf("transactions.submit { completed ->", "onRestore = {", "RestoreButton(") + OUTER),
            sites(paywall, Regex("""\brestorePurchases\s*\(""")))
        assertEquals(listOf("RestoreButton" to RESTORE_CLICK), sites(paywall, Regex("""\bonClick\s*=\s*onRestore\b""")))
        assertEquals(listOf("forceSyncSubmitted" to SYNC), sites(manager, Regex("""\bsyncPurchases\s*\(""")))
        assertEquals(setOf(paywall), naming("restorePurchases"))
        assertEquals(setOf(manager), naming("syncPurchases"))
    }

    private companion object {
        /** The Paywall body's brackets around the two buttons, innermost first: the scrolling column in the screen's box. */
        val OUTER = listOf("Column( ) {", "Box( ) {")
        /** The restore text's click, in its centring box. */
        val RESTORE_CLICK = listOf("modifier = Modifier.clickable(", "Text(", "Box( ) {")
        /** The receipt sync is started under its own submitted transaction. */
        val SYNC = listOf("val binding = submitTransaction(request) { binding ->")
    }
}
