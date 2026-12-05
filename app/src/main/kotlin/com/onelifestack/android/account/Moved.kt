package com.onelifestack.android.account

/*
 * The Keystore-backed store moved to the shared `:account` module (phase 1b), so every OneLifeStack app keeps its
 * tokens the same way. The app keeps its old names.
 */
typealias Secrets = com.onelifestack.account.Secrets
typealias SecretsLost = com.onelifestack.account.SecretsLost
typealias SecretStore = com.onelifestack.account.SecretStore
