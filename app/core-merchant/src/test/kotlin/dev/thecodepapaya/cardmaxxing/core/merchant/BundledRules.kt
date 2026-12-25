package dev.thecodepapaya.cardmaxxing.core.merchant

import dev.thecodepapaya.cardmaxxing.core.model.pack.BundledPack

/** The rules the app ships (data/pack/merchant_rules.json). */
internal val bundledRules: MerchantRules by lazy { MerchantRules.parse(BundledPack.read("merchant_rules.json")) }
