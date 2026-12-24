package dev.thecodepapaya.cardmaxxing.net

import dev.thecodepapaya.cardmaxxing.core.ports.SnapshotVerifier
import dev.thecodepapaya.cardmaxxing.core.ports.TemplateBackend
import java.net.URI
import java.time.Clock

/**
 * Build-time settings for the net package. Debug builds talk to the local dev stack or to production, chosen by
 * debugApiTarget in app/build.gradle.kts; release builds always to production. The app wiring fills it from BuildConfig:
 * `NetBuildConfig(BuildConfig.API_BASE_URL, BuildConfig.APP_TOKEN, BuildConfig.CATALOG_KEYS, debug = BuildConfig.DEBUG)`.
 */
data class NetBuildConfig(
    val apiBaseUrl: String,
    val appToken: String,
    /**
     * The Ed25519 public keys catalog snapshots are verified against, as `keyId=base64` pairs ([CatalogKeys.parseSpec]):
     * the SNAPSHOT_KEY_ID and SNAPSHOT_PUBLIC_KEY of each accepted key pair (server-interfaces.md). Two while a new
     * signing key is rolled out. Gradle property ccCatalogKeys; a debug build targeting LOCAL has the published test key.
     */
    val catalogKeys: String,
    /** Debug builds may use plain http to a local server and accept the published test key; release builds never. */
    val debug: Boolean,
) {
    init {
        // Fail fast on a misconfigured build instead of crashing later or silently rejecting every snapshot.
        require(apiBaseUrl.isNotBlank()) { "BuildConfig.API_BASE_URL is blank" }
        if (!debug) {
            require(!isLocalHost(apiBaseUrl)) { "BuildConfig.API_BASE_URL is a local address in a release build" }
            require(appToken.isNotBlank()) { "BuildConfig.APP_TOKEN is blank in a release build" }
            require(catalogKeys.isNotBlank()) { "BuildConfig.CATALOG_KEYS is blank in a release build" }
        }
    }

    companion object {
        /**
         * True for the addresses a local API is reached at: this machine, or the emulator's host (10.0.2.2). A release
         * build never talks to one; app/build.gradle.kts already refuses to package it (checkReleaseApiBaseUrl).
         */
        fun isLocalHost(url: String): Boolean {
            val host = runCatching { URI(url).host }.getOrNull()
                ?.lowercase()?.removeSurrounding("[", "]")?.trimEnd('.') ?: return false
            return host == "localhost" || host.endsWith(".localhost") || host.startsWith("127.") || host == "::1" ||
                host == "0.0.0.0" || host == "10.0.2.2"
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
    val keys: CatalogKeys = CatalogKeys.forBuild(config.catalogKeys, allowTestKey = config.debug)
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
