package com.jay.fxi.data.remote

import com.jay.fxi.data.entitlements.PremiumAccessCoordinator
import com.jay.fxi.data.entitlements.TopicAccessSnapshot
import com.jay.fxi.data.entitlements.TopicGrantIssuer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** L1의 네 BOUNDARY_INPUT 전용. PAC 상태·marker·desired·consumed·ladder에는 쓰지 않는다. */
internal class S64cSamePermitInput {
    private lateinit var pac: PremiumAccessCoordinator
    private var supplied: TopicAccessSnapshot? = null
    private val revision = MutableStateFlow(0L)
    val reads = mutableListOf<TopicAccessSnapshot>()
    fun attach(original: PremiumAccessCoordinator) {
        check(!this::pac.isInitialized)
        pac = original
        val checker = checkNotNull(pac.onAccessPublishedForTest as? com.jay.fxi.data.entitlements.KrxOnPublicationCheck)
        checker.observe { snapshot ->
            if (supplied == null) revision.value = snapshot.revision
        }
        revision.value = pac.accessSnapshot.revision
    }
    fun read(): TopicAccessSnapshot = (supplied ?: pac.accessSnapshot).also { reads += it }
    fun supply(boundary: TopicAccessSnapshot) {
        // 실제 PAC에서 얻은 owner/grant/key/epoch를 보존한다. ci/revision/block만 경계 입력이다.
        val original = pac.accessSnapshot
        check(boundary.facts.token == original.facts.token && boundary.facts.binding == original.facts.binding &&
            boundary.facts.recordFence == original.facts.recordFence &&
            boundary.facts.decisionGeneration == original.facts.decisionGeneration &&
            boundary.krxPermitSeq == original.krxPermitSeq) { "precondition(D06-SAMEP):boundary-original-identity" }
        check(boundary.revision > revision.value) { "precondition(D06-SAMEP):boundary-monotonic-revision" }
        supplied = boundary
        revision.value = boundary.revision
    }
    fun repeatRevision() {
        supply(checkNotNull(supplied) { "precondition(D06-SAMEP):repeat-after-boundary" }
            .copy(revision = revision.value + 1L))
    }
    fun issuer(original: TopicGrantIssuer): TopicGrantIssuer = object : TopicGrantIssuer by original {
        override val accessRevisions: StateFlow<Long> get() = revision
        override suspend fun topicGrantResult(): com.jay.fxi.data.entitlements.TopicGrantResult {
            val result = original.topicGrantResult()
            // 알림과 응답은 같은 경계 입력이다. 실제 grant/cause와 PAC는 그대로 보존한다.
            return if (supplied == null) result else result.copy(snapshot = read())
        }
    }
}
