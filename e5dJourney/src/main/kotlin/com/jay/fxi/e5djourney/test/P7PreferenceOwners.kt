package com.jay.fxi.e5djourney.test

import android.content.Intent
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue

/**
 * S10-9 P-7 (`R4c/S10/s10_9/p7_design.claude.r3.md` "소유 판정"): which account last wrote each stored name of the four stores the
 * account deletion purges per owner, read from each store's file just before and just after each of the app's own writes
 * (`s106 p7-write`). No key name of the app is spelled here: a name belongs to the account whose write added it or changed its
 * value, and a name a later write removed belongs to no one. Between two writes no file may change, and every write changes its
 * file: each one writes a value no earlier write left there, so a write that stored nothing is not taken as written.
 */
internal class P7PreferenceOwners {
    /** A stored name's last writer: the account and the write's target. */
    data class Writer(val uid: String, val target: String)

    private val writers = HashMap<String, HashMap<String, Writer>>()
    private val last = HashMap<String, Map<String, String>>()

    /** Takes one `p7-write` answer: [uid]'s writes, in order. */
    fun record(uid: String, answer: JSONObject) {
        assertEquals("P-7: the writes are $uid's", uid, answer.getString("uid"))
        val steps = answer.getJSONArray("steps")
        for (i in 0 until steps.length()) {
            val step = steps.getJSONObject(i)
            val file = step.getString("file")
            val before = values(step.getJSONObject("before"))
            last[file]?.let { assertEquals("P-7: $file changed between the writes", it, before) }
            val after = values(step.getJSONObject("after"))
            assertNotEquals("P-7: $uid's ${step.getString("target")} changed nothing in $file", before, after)
            val names = writers.getOrPut(file) { HashMap() }
            names.keys.retainAll(after.keys)
            for ((name, value) in after) if (before[name] != value) names[name] = Writer(uid, step.getString("target"))
            last[file] = after
        }
    }

    /** The names of [file] that [uid] last wrote and that [stored] still holds. */
    fun owned(uid: String, file: String, stored: Map<String, String>): Set<String> =
        writers[file].orEmpty().filter { (name, writer) -> writer.uid == uid && name in stored }.keys

    /** The targets [uid] last wrote in [file] whose names [stored] still holds. */
    fun targets(uid: String, file: String, stored: Map<String, String>): Set<String> =
        writers[file].orEmpty().filter { (name, writer) -> writer.uid == uid && name in stored }.values.map { it.target }.toSet()

    /** The four stores, as read ([files]), are exactly as the last writes left them. */
    fun assertAsWritten(label: String, files: Map<String, Map<String, String>>) {
        assertEquals("$label: the four stores were all written", files.keys, last.keys)
        for ((file, values) in last) assertEquals("$label: $file is as the last write left it", values, files[file])
    }

    /**
     * In [stored] (the files just before the deletion), [owner]'s names to be removed exist in each file, and [other] keeps its
     * names in the stores both accounts write side by side. In [otherFile], which holds several writes, each account's own
     * writes are named: [ownerTargets] for [owner], [otherTargets] for [other].
     */
    fun assertBothPresent(label: String, stored: Map<String, Map<String, String>>, owner: String, other: String,
                          sideBySide: Set<String>, otherFile: String, ownerTargets: Set<String>, otherTargets: Set<String>) {
        for ((file, values) in stored) assertTrue("$label: $owner's names in $file: $values", owned(owner, file, values).isNotEmpty())
        for (file in sideBySide) assertTrue("$label: $other's names in $file: ${stored[file]}", owned(other, file, stored.getValue(file)).isNotEmpty())
        assertTrue("$label: $owner's ${ownerTargets.sorted()} in $otherFile: ${stored[otherFile]}",
            targets(owner, otherFile, stored.getValue(otherFile)).containsAll(ownerTargets))
        assertTrue("$label: $other's ${otherTargets.sorted()} in $otherFile: ${stored[otherFile]}",
            targets(other, otherFile, stored.getValue(otherFile)).containsAll(otherTargets))
    }

    /**
     * The write order both scenes use (design r3), each value a different one: A's values (A must be signed in), B's, then back
     * to A, whose free series alone is written again once the fence and the access file's owner are both A. Each switch waits for
     * both, B's too: the access file's owner can land after the fence, so a wait for A alone could pass on the owner A left before B
     * and B's landing could follow it (P-13 journey r3, g). [send] is the scene's `s106` command; [until] its wait.
     *
     * S10-9 L4 (Astra design r1 A), [bankLast]: neither of the first two writes chooses a bank, and A's last write chooses A's bank
     * with the free series, so A is the bank choice's last owner when the premium settings read A's choice (a read for another
     * owner clears it).
     */
    fun writeInOrder(send: (String, Intent.() -> Unit) -> JSONObject, bankLast: Boolean = false, until: (String, () -> Boolean) -> Unit) {
        fun write(uid: String, value: String, tab: String?) = record(uid, send("p7-write") {
            putExtra("uid", uid)
            putExtra("value", value)
            if (tab == null) putExtra(if (bankLast) "bankAndSeries" else "seriesOnly", true) else putExtra("tab", tab)
            if (tab != null && bankLast) putExtra("skipBank", true)
        })
        fun session(uid: String) {
            send("session") { putExtra("uid", uid) }
            until("$uid signed in") {
                send("inspect") {}.let { it.optString("fenceUid") == uid && it.optString("accessOwner") == uid }
            }
        }
        write(A, "p7-$A", "JPY")
        session(B)
        write(B, "p7-$B", "EUR")
        session(A)
        write(A, "p7-$A-again", null)
    }

    companion object {
        const val A = "u1"
        const val B = "u2"

        /** The deletion's own files: the graph selections, the user's other choices, the free tab and the free series. */
        const val GRAPH = "fxi_backupable_user_intent"
        const val OTHER = "fxi_user_intent"
        const val FREE_TAB = "fxi_free_tab"
        const val FREE_GRAPH = "fxi_free_graph"
        val STORES = listOf(GRAPH, OTHER, FREE_TAB, FREE_GRAPH)

        /** The four files of a `p7Files` answer as name → value, an absent file as no names (a file that did not parse fails in the app). */
        fun files(p7Files: JSONObject): Map<String, Map<String, String>> {
            assertEquals("the four stores are read", STORES.toSet(), p7Files.keys().asSequence().toSet())
            return STORES.associateWith { values(p7Files.getJSONObject(it)) }
        }

        fun values(file: JSONObject): Map<String, String> {
            if (!file.getBoolean("present")) return emptyMap()
            val values = file.getJSONObject("values")
            return values.keys().asSequence().associateWith { values.getString(it) }
        }
    }
}
