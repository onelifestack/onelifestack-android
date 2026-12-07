package com.onelifestack.wellbeing.sync

import com.onelifestack.wellbeing.ui.AppController
import com.onelifestack.wellbeing.usage.LocalStore

/**
 * The one-time "this phone was unlinked" notice ([EverydayRunner.UNLINKED]), kept in the store's kv
 * ([Everyday.NOTICE]) by the same transaction as the erase, so it is found even when the job erased with the app
 * closed. Seen: removed, unless another notice took its place meanwhile. Off the main thread.
 */
class UnlinkedNotice(private val store: () -> LocalStore) : AppController.Notice {
    override fun pending(): Boolean = Everyday.noticeKind(store()) == Everyday.NOTICE_UNLINKED

    override fun seen() {
        val db = store()
        db.tx { if (Everyday.noticeKind(db) == Everyday.NOTICE_UNLINKED) db.deleteKv(Everyday.NOTICE) }
    }
}
