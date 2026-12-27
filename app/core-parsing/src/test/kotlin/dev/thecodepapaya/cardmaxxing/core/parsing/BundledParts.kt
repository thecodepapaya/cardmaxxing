package dev.thecodepapaya.cardmaxxing.core.parsing

import dev.thecodepapaya.cardmaxxing.core.model.pack.BundledPack
import dev.thecodepapaya.cardmaxxing.core.parsing.rules.ParseRules
import dev.thecodepapaya.cardmaxxing.core.parsing.rules.Wording
import dev.thecodepapaya.cardmaxxing.core.parsing.scrub.ScrubRules

/** The scrub rules the app ships (data/pack/scrub_rules.json). */
internal val bundledScrubRules: ScrubRules by lazy { ScrubRules.parse(BundledPack.read("scrub_rules.json")) }

/** The words the app ships (data/pack/parse_rules.json), and the reader over them. */
internal val bundledWording: Wording by lazy { Wording(ParseRules.parse(BundledPack.read("parse_rules.json"))) }
