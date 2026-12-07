package com.onelifestack.account;

import com.onelifestack.account.IAccountListener;

/**
 * The phone's OneLifeStack sign-in, lent by the app that holds it (com.onelifestack.app) to the other OneLifeStack
 * apps (same signing key only). Version 1.
 */
interface IAccount {
    /** {"signedIn":true,"userId":"...","email":"..."} or {"signedIn":false}. */
    String state();

    /** A current access token, or null when signed out. IllegalStateException("network") when it can't refresh. */
    String accessToken();

    /** Ends the sign-in for every app on this phone (server first). */
    void signOut();

    /** Told of every change (a sign-out above all) while the caller stays bound. */
    void listen(IAccountListener listener);

    /**
     * The caller's API call with this token was answered 401 device_unlinked: the holder ends that sign-in too (only
     * while the token is still its own). Added after version 1, last, so older holders simply ignore it.
     */
    void unlinked(String token);
}
