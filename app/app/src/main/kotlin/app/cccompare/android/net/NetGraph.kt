package app.cccompare.android.net

import app.cccompare.core.ports.SnapshotVerifier
import app.cccompare.core.ports.TemplateBackend
import java.time.Clock

/**
 * Build-time settings for the net package. The app wiring fills it from BuildConfig, for example
 * `NetBuildConfig(BuildConfig.API_BASE_URL, BuildConfig.APP_TOKEN, BuildConfig.CATALOG_KEY_ID,
 * BuildConfig.CATALOG_PUBLIC_KEY, debug = BuildConfig.DEBUG)`.
 */
data class NetBuildConfig(
    val apiBaseUrl: String,
    val appToken: String,
    /** SNAPSHOT_KEY_ID of the production key pair (server-interfaces.md); may be blank in debug builds. */
    val catalogKeyId: String,
    /** Base64 raw 32-byte Ed25519 public key for [catalogKeyId] (SNAPSHOT_PUBLIC_KEY). */
    val catalogPublicKeyBase64: String,
    /** Debug builds may use plain http to a local server and accept the published test key; release builds never. */
    val debug: Boolean,
) {
    init {
        // Fail fast on a misconfigured build instead of crashing later or silently rejecting every snapshot.
        require(apiBaseUrl.isNotBlank()) { "BuildConfig.API_BASE_URL is blank" }
        if (!debug) {
            require(appToken.isNotBlank()) { "BuildConfig.APP_TOKEN is blank in a release build" }
            require(catalogKeyId.isNotBlank() && catalogPublicKeyBase64.isNotBlank()) {
                "BuildConfig.CATALOG_KEY_ID / CATALOG_PUBLIC_KEY are blank in a release build"
            }
        }
    }
}

/** Wires the net package. Stores come from the data package. */
class NetGraph(
    config: NetBuildConfig,
    catalogStore: CatalogStore,
    templateStore: TemplateStore,
    syncState: SyncStateStore,
    onTemplatesChanged: suspend (TemplateSyncResult.Applied) -> Unit,
    clock: Clock = Clock.systemUTC(),
) {
    val client: ApiClient = ApiClient(ApiConfig(config.apiBaseUrl, config.appToken, allowCleartext = config.debug))
    val keys: CatalogKeys = CatalogKeys.forBuild(config.catalogKeyId, config.catalogPublicKeyBase64, allowTestKey = config.debug)
    val verifier: SnapshotVerifier = SignedSnapshotVerifier(keys)
    val templateBackend: TemplateBackend = HttpTemplateBackend(client)
    val coordinator: SyncCoordinator = SyncCoordinator(
        templates = TemplateSyncer(templateBackend, templateStore, clock),
        catalog = CatalogSync(client, verifier, catalogStore, clock),
        state = syncState,
        onTemplatesChanged = onTemplatesChanged,
        clock = clock,
    )
}
