package dev.thecodepapaya.cardmaxxing.data

/**
 * The schema of database version 2, statement for statement as Room wrote it in the released app v0.1.0: the
 * AppDatabase_Impl generated from the tag's own sources (`git archive v0.1.0`, `:app:kspDebugKotlin`) holds the same 27
 * statements in the same order, identity hash included (compared by script on 2026-12-25). Frozen: [MigrationTest] builds an old database from it. Do not
 * edit it when the entities change; add a new file for a later version instead.
 */
internal object SchemaV2 {
    const val VERSION = 2

    val STATEMENTS: List<String> = listOf(
        "CREATE TABLE IF NOT EXISTS `instruments` (`id` TEXT NOT NULL, `kind` TEXT NOT NULL, `issuer_id` TEXT, `last4` TEXT NOT NULL, `product_id` TEXT, `nickname` TEXT, `discovered_at` INTEGER NOT NULL, `discovered_from` TEXT, `card_since` TEXT, `statement_day_override` INTEGER, `archived` INTEGER NOT NULL, PRIMARY KEY(`id`))",
        "CREATE UNIQUE INDEX IF NOT EXISTS `index_instruments_issuer_id_kind_last4` ON `instruments` (`issuer_id`, `kind`, `last4`)",
        "CREATE TABLE IF NOT EXISTS `raw_sms` (`id` TEXT NOT NULL, `sender_header` TEXT NOT NULL, `sender_key` TEXT NOT NULL, `received_at` INTEGER NOT NULL, `body` TEXT NOT NULL, `status` TEXT NOT NULL, `parsed_by` TEXT, `template_id` TEXT, `parser_pipeline` INTEGER, `parser_template_set` INTEGER, `last_parsed_at` INTEGER, PRIMARY KEY(`id`))",
        "CREATE INDEX IF NOT EXISTS `index_raw_sms_status` ON `raw_sms` (`status`)",
        "CREATE INDEX IF NOT EXISTS `index_raw_sms_sender_key` ON `raw_sms` (`sender_key`)",
        "CREATE INDEX IF NOT EXISTS `index_raw_sms_received_at` ON `raw_sms` (`received_at`)",
        "CREATE TABLE IF NOT EXISTS `manual_entries` (`id` TEXT NOT NULL, `created_at` INTEGER NOT NULL, `payload_json` TEXT NOT NULL, PRIMARY KEY(`id`))",
        "CREATE TABLE IF NOT EXISTS `events` (`id` TEXT NOT NULL, `instrument_id` TEXT NOT NULL, `type` TEXT NOT NULL, `occurred_at` INTEGER NOT NULL, `local_date` TEXT NOT NULL, `source` TEXT NOT NULL, `raw_sms_id` TEXT, `amount` INTEGER, `rail` TEXT, `upi_ref` TEXT, `duplicate_of` TEXT, `payload_json` TEXT NOT NULL, PRIMARY KEY(`id`), FOREIGN KEY(`instrument_id`) REFERENCES `instruments`(`id`) ON UPDATE NO ACTION ON DELETE NO ACTION )",
        "CREATE INDEX IF NOT EXISTS `index_events_instrument_id_local_date` ON `events` (`instrument_id`, `local_date`)",
        "CREATE INDEX IF NOT EXISTS `index_events_type` ON `events` (`type`)",
        "CREATE INDEX IF NOT EXISTS `index_events_upi_ref` ON `events` (`upi_ref`)",
        "CREATE INDEX IF NOT EXISTS `index_events_raw_sms_id` ON `events` (`raw_sms_id`)",
        "CREATE TABLE IF NOT EXISTS `templates` (`id` TEXT NOT NULL, `version` INTEGER NOT NULL, `status` TEXT NOT NULL, `priority` INTEGER NOT NULL, `event_type` TEXT NOT NULL, `template_json` TEXT NOT NULL, PRIMARY KEY(`id`))",
        "CREATE INDEX IF NOT EXISTS `index_templates_status` ON `templates` (`status`)",
        "CREATE TABLE IF NOT EXISTS `template_senders` (`template_id` TEXT NOT NULL, `sender_key` TEXT NOT NULL, PRIMARY KEY(`template_id`, `sender_key`), FOREIGN KEY(`template_id`) REFERENCES `templates`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
        "CREATE INDEX IF NOT EXISTS `index_template_senders_sender_key` ON `template_senders` (`sender_key`)",
        "CREATE TABLE IF NOT EXISTS `template_state` (`template_id` TEXT NOT NULL, `first_seen_at` INTEGER NOT NULL, `last_matched_at` INTEGER, PRIMARY KEY(`template_id`))",
        "CREATE TABLE IF NOT EXISTS `review_queue` (`raw_sms_id` TEXT NOT NULL, `reason` TEXT NOT NULL, `detected_type` TEXT, `created_at` INTEGER NOT NULL, `attempts` INTEGER NOT NULL, `resolved_at` INTEGER, `resolution` TEXT, PRIMARY KEY(`raw_sms_id`), FOREIGN KEY(`raw_sms_id`) REFERENCES `raw_sms`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
        "CREATE INDEX IF NOT EXISTS `index_review_queue_resolved_at` ON `review_queue` (`resolved_at`)",
        "CREATE TABLE IF NOT EXISTS `balance_anchors` (`instrument_id` TEXT NOT NULL, `kind` TEXT NOT NULL, `amount` INTEGER NOT NULL, `observed_at` INTEGER NOT NULL, `source_event_id` TEXT NOT NULL, PRIMARY KEY(`instrument_id`, `kind`))",
        "CREATE TABLE IF NOT EXISTS `billing_cycle_estimates` (`instrument_id` TEXT NOT NULL, `statement_day` INTEGER, `method` TEXT NOT NULL, `confidence` REAL NOT NULL, `supporting_observations` INTEGER NOT NULL, `total_observations` INTEGER NOT NULL, `grace_days` INTEGER, `next_statement_date` TEXT, `next_due_date` TEXT, `computed_at` INTEGER NOT NULL, PRIMARY KEY(`instrument_id`))",
        "CREATE TABLE IF NOT EXISTS `catalog_snapshots` (`version` INTEGER NOT NULL, `content` BLOB NOT NULL, `envelope_json` TEXT NOT NULL, `installed_at` INTEGER NOT NULL, `active` INTEGER NOT NULL, PRIMARY KEY(`version`))",
        "CREATE INDEX IF NOT EXISTS `index_catalog_snapshots_active` ON `catalog_snapshots` (`active`)",
        "CREATE TABLE IF NOT EXISTS `sync_state` (`key` TEXT NOT NULL, `value` TEXT NOT NULL, PRIMARY KEY(`key`))",
        "CREATE TABLE IF NOT EXISTS `category_overrides` (`merchant_key` TEXT NOT NULL, `category` TEXT, `updated_at` INTEGER NOT NULL, PRIMARY KEY(`merchant_key`))",
        "CREATE TABLE IF NOT EXISTS room_master_table (id INTEGER PRIMARY KEY,identity_hash TEXT)",
        "INSERT OR REPLACE INTO room_master_table (id,identity_hash) VALUES(42, '794cf9667a8654b46c04342f6762d105')",
    )

    /** Tables holding the app's data, in an order that satisfies the foreign keys on insert. */
    val TABLES: List<String> = listOf(
        "instruments", "raw_sms", "manual_entries", "events", "templates", "template_senders", "template_state",
        "review_queue", "balance_anchors", "billing_cycle_estimates", "catalog_snapshots", "sync_state", "category_overrides",
    )
}
