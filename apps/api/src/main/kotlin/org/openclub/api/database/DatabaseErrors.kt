package org.openclub.api.database

import org.jooq.exception.DataAccessException

/**
 * True when PostgreSQL rejected the statement because of the data it was given: a data exception
 * (SQLSTATE class 22, such as a value that is too long), an integrity constraint (class 23: CHECK,
 * UNIQUE, NOT NULL, foreign key) or one of this schema's business-rule triggers, which use a plain
 * `RAISE EXCEPTION` (P0001). Anything else, such as a lost connection, a timeout, a serialization
 * failure or exhausted resources, is a server fault and must not be reported to the client as a
 * rejected request.
 */
internal fun DataAccessException.rejectedTheData(): Boolean {
    val state = sqlState()
    return state.startsWith("22") || state.startsWith("23") || state == "P0001"
}

/** The database's own rules refused the data (a constraint, a trigger, a value too long): a client error, not a server fault. */
internal class DataRefusedException(cause: DataAccessException) : RuntimeException("The database refused the data", cause)

/**
 * [DatabaseRuntime.onDatabaseThread] for work that writes user data: a refusal by the database's rules (see
 * [rejectedTheData]) becomes a [DataRefusedException], which a route answers as 4xx; any other failure is rethrown
 * unchanged and stays a 503. Routes use this instead of catching jOOQ exceptions themselves.
 */
internal suspend fun <T> DatabaseRuntime.onDatabaseThreadRefusingBadData(block: (org.jooq.DSLContext) -> T): T = try {
    onDatabaseThread(block)
} catch (failure: DataAccessException) {
    if (failure.rejectedTheData()) throw DataRefusedException(failure) else throw failure
}
