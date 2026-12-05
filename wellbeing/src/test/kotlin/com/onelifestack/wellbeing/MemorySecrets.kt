package com.onelifestack.wellbeing

import com.onelifestack.account.Secrets

/** Secrets in memory (the account module's test fake, which this module's tests can't see). */
class MemorySecrets : Secrets {
    val values = LinkedHashMap<String, ByteArray>()
    override fun get(name: String): ByteArray? = synchronized(values) { values[name]?.copyOf() }
    override fun putAll(values: Map<String, ByteArray>) = synchronized(this.values) { values.forEach { (k, v) -> this.values[k] = v.copyOf() } }
    override fun remove(vararg names: String) = synchronized(values) { names.forEach { values.remove(it) } }
    override fun clear() = synchronized(values) { values.clear() }
}
