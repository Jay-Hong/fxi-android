package com.jay.fxi.data.local

import com.jay.fxi.data.entitlements.PurgeScope
import com.jay.fxi.data.entitlements.purge.PurgeCause
import com.jay.fxi.data.entitlements.purge.PurgeClassification
import com.jay.fxi.data.entitlements.purge.PurgeTarget
import com.jay.fxi.data.entitlements.purge.TargetDisposition

/** S10 retains the compatible news file for every interpretable cause. A null answer leaves policy to its owner. */
internal object NewsCacheRetention {
    internal suspend fun disposition(target: PurgeTarget, axis: PurgeScope, cause: PurgeCause?): TargetDisposition? =
        if (cause != null && axis == PurgeScope.USER && axis in target.scopes &&
            target.classification == PurgeClassification.UNDER_REVIEW && target.id == "file:news_cache"
        ) TargetDisposition.NOT_APPLICABLE else null
}
