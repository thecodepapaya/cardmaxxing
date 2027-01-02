package dev.thecodepapaya.cardmaxxing.ui.common

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import dev.thecodepapaya.cardmaxxing.R
import dev.thecodepapaya.cardmaxxing.core.model.AccountKind

/** What an account is, in the words people use for it (ui-design.md "Kind of account"): a caption, never part of a name. */
@Composable
fun accountKindLabel(kind: AccountKind): String = stringResource(
    when (kind) {
        AccountKind.PPF -> R.string.account_kind_ppf
        AccountKind.SUKANYA_SAMRIDDHI -> R.string.account_kind_ssy
        AccountKind.RECURRING_DEPOSIT -> R.string.account_kind_recurring_deposit
        AccountKind.FIXED_DEPOSIT -> R.string.account_kind_fixed_deposit
    },
)
