package ikken.core.share

import kotlin.time.Instant

class FakeShareStore : ShareStore {
    val rows = LinkedHashMap<String, PanelShare>()

    override suspend fun insert(share: PanelShare) {
        rows[share.tokenHash] = share
    }

    override suspend fun findByHash(tokenHash: String) = rows[tokenHash]

    override suspend fun deleteExpired(now: Instant): Int {
        val expired = rows.values.filter { it.expiresAt <= now }
        expired.forEach { rows.remove(it.tokenHash) }
        return expired.size
    }
}
