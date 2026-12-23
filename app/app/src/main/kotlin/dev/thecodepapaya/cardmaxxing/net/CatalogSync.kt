package dev.thecodepapaya.cardmaxxing.net

import dev.thecodepapaya.cardmaxxing.core.ports.SnapshotVerification
import dev.thecodepapaya.cardmaxxing.core.ports.SnapshotVerifier
import java.io.IOException
import java.time.Clock

sealed interface CatalogSyncResult {
    /** The server has no snapshot yet. */
    data object NoneAvailable : CatalogSyncResult

    data class UpToDate(val version: Long) : CatalogSyncResult

    data class Installed(val version: Long, val previous: Long?) : CatalogSyncResult

    /** Downloaded but refused by verification; nothing was stored. Retrying will not help until the server changes. */
    data class Rejected(val version: Long, val reason: String) : CatalogSyncResult

    /** Network or protocol failure; worth retrying later. */
    data class Failed(val cause: IOException) : CatalogSyncResult
}

/**
 * D14, D53: fetch the newest snapshot metadata, download the bytes when newer than the installed version, verify
 * them (size, sha256, Ed25519 signature with an embedded key, then schema and cross-references) and only then store
 * them. On first launch nothing is installed, so the latest snapshot is downloaded in full.
 */
class CatalogSync(
    private val client: ApiClient,
    private val verifier: SnapshotVerifier,
    private val store: CatalogStore,
    private val clock: Clock = Clock.systemUTC(),
) {
    suspend fun sync(): CatalogSyncResult {
        val installed = store.installedVersion()
        return try {
            val meta = client.latestCatalog() ?: return CatalogSyncResult.NoneAvailable
            if (installed != null && meta.snapshotVersion <= installed) return CatalogSyncResult.UpToDate(installed)
            if (!meta.url.startsWith("/") || meta.url.startsWith("//")) {
                return CatalogSyncResult.Rejected(meta.snapshotVersion, "snapshot url is not a path on the API host")
            }
            if (meta.sizeBytes < 0 || meta.sizeBytes > client.maxSnapshotBytes) {
                return CatalogSyncResult.Rejected(meta.snapshotVersion, "snapshot size ${meta.sizeBytes} out of range")
            }
            val bytes = client.snapshotBytes(meta.url)
            val envelope = meta.envelope()
            when (val v = verifier.verify(bytes, envelope, installed)) {
                is SnapshotVerification.Invalid -> CatalogSyncResult.Rejected(meta.snapshotVersion, v.reason)
                is SnapshotVerification.Valid -> {
                    store.install(bytes, envelope, v.snapshot, clock.instant())
                    CatalogSyncResult.Installed(v.snapshot.snapshotVersion, installed)
                }
            }
        } catch (e: IOException) {
            CatalogSyncResult.Failed(e)
        }
    }
}
