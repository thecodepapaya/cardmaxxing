package dev.thecodepapaya.cardmaxxing.core.parsing

import dev.thecodepapaya.cardmaxxing.core.model.pack.BundledPack
import dev.thecodepapaya.cardmaxxing.core.parsing.scrub.ScrubRules

/** The scrub rules the app ships (data/pack/scrub_rules.json). */
internal val bundledScrubRules: ScrubRules by lazy { ScrubRules.parse(BundledPack.read("scrub_rules.json")) }
