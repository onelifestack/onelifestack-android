package com.onelifestack.account;

interface IAccountListener {
    /** The new state, as IAccount.state() gives it. */
    oneway void changed(String state);
}
