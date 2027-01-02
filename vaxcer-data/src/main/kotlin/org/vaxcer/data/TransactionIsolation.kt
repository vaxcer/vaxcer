package org.vaxcer.data

/** Isolation level of a transaction. The database decides which levels it supports and what each level prevents. */
public enum class TransactionIsolation {
    READ_UNCOMMITTED,
    READ_COMMITTED,
    REPEATABLE_READ,
    SERIALIZABLE,
}
