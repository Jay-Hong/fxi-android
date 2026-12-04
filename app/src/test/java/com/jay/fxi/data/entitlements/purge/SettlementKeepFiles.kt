package com.jay.fxi.data.entitlements.purge

import com.jay.fxi.data.entitlements.DataStoreAccessEpochStore
import com.jay.fxi.data.entitlements.PurgeResult
import com.jay.fxi.data.entitlements.PurgeScope
import com.jay.fxi.data.entitlements.control.RestartRead
import java.io.File
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** A file per destination and namespace. The writer and revalidation share the same exclusion. */
internal class SettlementKeepFiles(private val root: File, private val owner: DataStoreAccessEpochStore) : SettlementKeepPort {
    val exclusion = Mutex()
    var beforeLock: suspend () -> Unit = {}
    val calls = mutableListOf<Pair<KeepDestination, SettlementKeep>>()
    val ownerCalls = mutableListOf<String>()
    var removals = 0
        private set

    private fun directory(id: String) = File(root, id)
    private fun contents(id: String) = checkNotNull(directory(id).listFiles()).toList()

    init {
        check(root.mkdirs())
        for (destination in KeepDestination.entries) check(directory(destination.name).mkdir())
        for (target in PurgeManifest.TARGETS) check(directory(target.id).mkdir())
    }

    fun put(destination: KeepDestination, uid: String, user: String, cap: String): File =
        File(directory(destination.name), "$uid~$user~$cap").apply { writeText(name) }

    private suspend fun latest() = (PurgeControlConfirmedRead(owner).read() as? RestartRead.Confirmed)?.snapshot

    fun executor() =
        SettlementAxisExecutor(this, { action ->
            beforeLock()
            exclusion.withLock { action(latest()) }
        }, { _, _ -> PurgeResult.Deferred("known row") }) { target, _, _ ->
            ownerCalls += target.id
            if (contents(target.id).isEmpty()) PurgeResult.Completed else PurgeResult.Deferred(target.id)
        }

    override suspend fun retire(destination: KeepDestination, keep: SettlementKeep): PurgeResult {
        calls += destination to keep
        val latest = latest() ?: return PurgeResult.Deferred("unconfirmed")
        if (!keep.stillCurrent(latest)) return PurgeResult.Deferred("stale")
        fun kept(file: File): Boolean {
            val (uid, user, capability) = file.name.split('~')
            return uid == keep.currentOwnerUid && user == keep.currentUserAccessEpoch &&
                (keep.axis == PurgeScope.USER || capability == keep.currentCapabilityEpoch)
        }
        for (file in contents(destination.name).filterNot(::kept)) {
            check(file.delete())
            removals++
        }
        return if (contents(destination.name).all(::kept)) PurgeResult.Completed else PurgeResult.Deferred(destination.name)
    }
}
