package com.onelifestack.android.account

import com.onelifestack.account.AccountService
import com.onelifestack.account.TokenHolder
import com.onelifestack.android.usage.ScreenTimeService

/** This app holds the phone's account: other OneLifeStack apps (same key) borrow it here (phase 1b). */
class OlsAccountService : AccountService() {
    override fun holder(): TokenHolder = ScreenTimeService.get(this).account
}
