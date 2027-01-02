package org.vaxcer.data

import io.r2dbc.spi.Connection
import io.r2dbc.spi.IsolationLevel
import io.r2dbc.spi.Option
import io.r2dbc.spi.R2dbcException
import io.r2dbc.spi.R2dbcTimeoutException
import io.r2dbc.spi.Result
import io.r2dbc.spi.RowMetadata
import io.r2dbc.spi.Statement
import io.r2dbc.spi.TransactionDefinition
import io.r2dbc.spi.ValidationDepth
import org.vaxcer.core.PendingEvents
import org.vaxcer.core.TransactionElement
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.fold
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.reactive.asFlow
import kotlinx.coroutines.reactive.awaitFirstOrNull
import kotlinx.coroutines.reactive.awaitSingle
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.reactivestreams.Publisher
import org.slf4j.LoggerFactory
import reactor.core.publisher.Flux
import reactor.core.publisher.Mono
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.reflect.KClass
import kotlin.reflect.KProperty1
import kotlin.time.toJavaDuration

// R2DBC cleanup only awaits nonblocking driver operations. Resume on the callback thread so
// a full application worker queue cannot reject rollback, session restoration or connection release.
private val connectionCleanup = NonCancellable + Dispatchers.Unconfined

/** Whether the query may still run. A flow collection that stops early also counts. */
private suspend fun Throwable.isInterruption(): Boolean = this is CancellationException || !currentCoroutineContext().isActive

/** A driver exception is the answer of the database. After any other failure, the command can still run. */
private suspend fun Throwable.leavesCommandRunning(): Boolean = this !is R2dbcException || isInterruption()

/** Who uses the connection next after a transaction ends. */
// TODO: Remove CALLER and its branches in 1.8.0 or later, together with transactional(connection, ...) (#251).
internal enum class ConnectionOwner { POOL, SESSION, CALLER }

internal fun TransactionIsolation.toR2dbc(): IsolationLevel = when (this) {
    TransactionIsolation.READ_UNCOMMITTED -> IsolationLevel.READ_UNCOMMITTED
    TransactionIsolation.READ_COMMITTED -> IsolationLevel.READ_COMMITTED
    TransactionIsolation.REPEATABLE_READ -> IsolationLevel.REPEATABLE_READ
    TransactionIsolation.SERIALIZABLE -> IsolationLevel.SERIALIZABLE
}

/**
 * Executes SQL with suspending operations that leave the event loop free.
 *
 * ```
 * val user = db.sql("select * from users where id = :id").bind("id", id).mapTo<User>().oneOrNull()
 * val ids = db.sql("select id from users where status in (:statuses)").bind("statuses", listOf("A", "B")).mapTo<Long>().list()
 * db.transactional {
 *     db.sql("update accounts set balance = balance - :amount where id = :from")...execute()
 *     db.sql("update accounts set balance = balance + :amount where id = :to")...execute()
 * }
 * ```
 */
public class DatabaseClient(public val database: Database) {
    public val dialect: Dialect get() = database.dialect

    public fun sql(sql: String): Query = Query(this, sql)

    /** Runs SQL on a connection borrowed from this database. Consume results before releasing the connection. */
    // TODO: Remove in 1.8.0 or later (#251).
    @Deprecated(
        message = "Use sql on the session from withSession instead. sql with an R2DBC Connection is scheduled for removal in vaxcer 1.8.0 or later.",
        replaceWith = ReplaceWith("connection.sql(sql)"),
        level = DeprecationLevel.WARNING,
    )
    public fun sql(connection: Connection, sql: String): Query = Query(this, sql, connection)

    /** Maps a table with one or more primary key columns. */
    public inline fun <reified T : Any> table(
        name: String,
        primaryKey: List<KProperty1<T, *>>,
        columns: Map<out KProperty1<T, *>, String> = emptyMap(),
        configure: JsonColumns<T>.() -> Unit = {},
    ): MappedTable<T> = MappedTable(this, T::class, name, primaryKey, columns, JsonColumns<T>().apply(configure))

    /** Maps a data class to a table for single-key CRUD. Column overrides use references to constructor properties. */
    public inline fun <reified T : Any, reified ID : Any> table(
        name: String,
        id: KProperty1<T, ID?>,
        columns: Map<out KProperty1<T, *>, String> = emptyMap(),
    ): EntityTable<T, ID> = EntityTable(this, T::class, ID::class, name, id, columns)

    /** Maps typed JSON properties with application-supplied codecs. */
    public inline fun <reified T : Any, reified ID : Any> table(
        name: String,
        id: KProperty1<T, ID?>,
        columns: Map<out KProperty1<T, *>, String> = emptyMap(),
        configure: JsonColumns<T>.() -> Unit,
    ): EntityTable<T, ID> = EntityTable(this, T::class, ID::class, name, id, columns, JsonColumns<T>().apply(configure))

    /** Whether the current coroutine runs in a transaction on this database. A transaction that SQL started in a session does not count. */
    public suspend fun isInTransaction(): Boolean = currentBinding() != null

    /** Returns the connection bound to this database in the current coroutine, if any. */
    // TODO: Remove in 1.8.0 or later (#251).
    @Deprecated(
        message = "Use currentR2dbcConnection from org.vaxcer.data.r2dbc instead, or isInTransaction to check for a transaction. currentTransactionConnection is scheduled for removal in vaxcer 1.8.0 or later.",
        replaceWith = ReplaceWith("currentR2dbcConnection()", "org.vaxcer.data.r2dbc.currentR2dbcConnection"),
        level = DeprecationLevel.WARNING,
    )
    public suspend fun currentTransactionConnection(): Connection? = boundConnection()

    internal suspend fun boundConnection(): Connection? = currentBinding()?.connection

    private suspend fun currentBinding(): Binding? = currentCoroutineContext()[TransactionContext]?.bindings?.get(database)

    /**
     * Binds an already active transaction. Its owner must commit, roll back, and release [connection].
     * Calls that join the transaction record `AFTER_COMMIT` events into the [PendingEvents] of the context that binds it.
     */
    // TODO: Remove in 1.8.0 or later (#251).
    @Deprecated(
        message = "Use withR2dbcTransaction from org.vaxcer.data.r2dbc instead. withTransactionConnection is scheduled for removal in vaxcer 1.8.0 or later.",
        replaceWith = ReplaceWith("withR2dbcTransaction(connection, block)", "org.vaxcer.data.r2dbc.withR2dbcTransaction"),
        level = DeprecationLevel.WARNING,
    )
    public suspend fun <T> withTransactionConnection(connection: Connection, block: suspend CoroutineScope.() -> T): T =
        bindTransaction(connection, block)

    internal suspend fun <T> bindTransaction(connection: Connection, block: suspend CoroutineScope.() -> T): T {
        val context = currentCoroutineContext()
        val bindings = context[TransactionContext]?.bindings.orEmpty()
        val current = bindings[database]
        if (current?.connection === connection) return join(current, block)
        check(current == null) { "A different transaction is already active for this database" }
        return withContext(TransactionContext(bindings + (database to Binding(connection, context[PendingEvents]))), block)
    }

    // A transaction on another database can start in between, so record events into the joined transaction instead.
    private suspend fun <T> join(binding: Binding, block: suspend CoroutineScope.() -> T): T =
        withContext(binding.events ?: EmptyCoroutineContext, block)

    /**
     * Runs all queries in [block] in one transaction. On failure, rolls back and rethrows the exception.
     * If the rollback gets no answer within 5 seconds, discards the connection. The database then ends the transaction.
     * Joins the current transaction if it belongs to the same database, even inside a transaction on another database.
     * A joined call records events into the joined transaction.
     * Cancellation during the commit does not interrupt it. The call waits for the commit to finish.
     * If `commit-timeout` ends this wait, throws [UnknownCommitOutcomeException] without a rollback.
     * Starts `AFTER_COMMIT` event listeners published in the transaction right after the commit, and waits for them after the connection release.
     *
     * Run queries sequentially inside the block. A transaction uses one connection.
     */
    public suspend fun <T> transactional(
        readOnly: Boolean = false,
        block: suspend CoroutineScope.() -> T,
    ): T = transaction(null, readOnly, block)

    /** Runs all queries in [block] in one transaction with the given [isolation] level. A call that joins a transaction ignores [isolation]. */
    public suspend fun <T> transactional(
        isolation: TransactionIsolation,
        readOnly: Boolean = false,
        block: suspend CoroutineScope.() -> T,
    ): T = transaction(isolation.toR2dbc(), readOnly, block)

    /** Runs all queries in [block] in one transaction with an R2DBC [isolation] level. */
    // TODO: Remove in 1.8.0 or later (#251).
    @Deprecated(
        message = "Use TransactionIsolation instead. transactional with an R2DBC IsolationLevel is scheduled for removal in vaxcer 1.8.0 or later.",
        level = DeprecationLevel.WARNING,
    )
    public suspend fun <T> transactional(
        isolation: IsolationLevel? = null,
        readOnly: Boolean = false,
        block: suspend CoroutineScope.() -> T,
    ): T = transaction(isolation, readOnly, block)

    private suspend fun <T> transaction(isolation: IsolationLevel?, readOnly: Boolean, block: suspend CoroutineScope.() -> T): T {
        currentBinding()?.let { return join(it, block) }
        val (result, listeners) = borrow { runTransaction(it, isolation, readOnly, ConnectionOwner.POOL, block) }
        listeners.join()
        return result
    }

    /**
     * Runs a transaction on a caller-supplied [connection] from this database. The caller retains the connection.
     * Supply an idle connection in auto-commit mode and use it sequentially. After commit or rollback,
     * this method restores auto-commit mode. Nested calls join the transaction on the same connection.
     * Use [org.vaxcer.data.r2dbc.withR2dbcTransaction] when the caller already began a transaction.
     * `AFTER_COMMIT` event listeners run after the commit while the caller still holds [connection].
     *
     * After an [UnknownCommitOutcomeException], the commit may still be in flight on [connection]. The caller must discard it.
     * The same applies if the rollback or the auto-commit reset gets no answer within 5 seconds. The [R2dbcTimeoutException]
     * is suppressed on the original failure. If the transaction already committed, this method throws it.
     * If the connection comes from [withConnection], stop using it. The client discards it when that block returns.
     */
    // TODO: Remove in 1.8.0 or later (#251).
    @Deprecated(
        message = "Use transactional on the session from withSession instead. transactional with an R2DBC Connection is scheduled for removal in vaxcer 1.8.0 or later.",
        replaceWith = ReplaceWith("connection.transactional(isolation, readOnly, block)"),
        level = DeprecationLevel.WARNING,
    )
    public suspend fun <T> transactional(
        connection: Connection,
        isolation: IsolationLevel? = null,
        readOnly: Boolean = false,
        block: suspend CoroutineScope.() -> T,
    ): T = transactionOn(connection, isolation, readOnly, ConnectionOwner.CALLER, block)

    /** Runs a transaction on a connection that [owner] keeps, or joins the transaction that is active on it. */
    internal suspend fun <T> transactionOn(
        connection: Connection,
        isolation: IsolationLevel?,
        readOnly: Boolean,
        owner: ConnectionOwner,
        block: suspend CoroutineScope.() -> T,
    ): T {
        val current = currentBinding()
        if (current?.connection === connection) return join(current, block)
        check(current == null) { "A different transaction is already active for this database" }
        check(connection.isAutoCommit) {
            if (owner == ConnectionOwner.SESSION) "SQL started a transaction in this session. End it before you call transactional"
            else "The supplied connection must be in auto-commit mode. Use withR2dbcTransaction for an active transaction"
        }
        val (result, listeners) = runTransaction(connection, isolation, readOnly, owner, block)
        listeners.join()
        return result
    }

    private suspend fun <T> runTransaction(
        connection: Connection,
        isolation: IsolationLevel?,
        readOnly: Boolean,
        owner: ConnectionOwner,
        block: suspend CoroutineScope.() -> T,
    ): Pair<T, Job> {
        currentCoroutineContext().ensureActive()
        // Finish an in-flight operation before handing a borrowed session back to its caller.
        val driverContext = if (owner == ConnectionOwner.CALLER) NonCancellable else EmptyCoroutineContext
        var replacedH2Level: String? = null
        var started = false
        val outcome = runCatching {
            val level = when (dialect) {
                Dialect.H2 -> {
                    if (isolation != null) withContext(driverContext) { replacedH2Level = replaceH2Level(connection, isolation.asSql()) }
                    null
                }
                // The Oracle driver requires exactly one attribute. An Oracle read-only transaction is already serializable.
                Dialect.ORACLE -> if (readOnly) isolation.takeUnless { it == IsolationLevel.SERIALIZABLE }
                    else isolation ?: connection.transactionIsolationLevel
                else -> isolation
            }
            withContext(driverContext) { connection.beginTransaction(definition(level, readOnly)).awaitFirstOrNull() }
            started = true
            val events = PendingEvents(currentCoroutineContext())
            val result = withContext(events) { bindTransaction(connection, block) }
            currentCoroutineContext().ensureActive()
            commit(connection)
            // Start before cleanup: a cancelled caller can fail the release, but the data is already committed.
            result to events.start()
        }
        val failure = outcome.exceptionOrNull()
        // BEGIN can still take effect. The next query of the session would then run in a transaction that nobody commits.
        if (owner == ConnectionOwner.SESSION && !started && failure?.leavesCommandRunning() == true) connection.abandon()
        // The commit may still be in flight. A rollback or session reset could wait without a limit.
        if (connection.isAbandoned()) return outcome.getOrThrow()
        try {
            withContext(connectionCleanup) {
                // These commands wait behind an unanswered query, so the caller needs a limit.
                withTimeoutOrNull(database.cleanupTimeout) {
                    if (failure != null) connection.rollbackTransaction().awaitFirstOrNull()
                    if (owner != ConnectionOwner.POOL && !connection.isAutoCommit) connection.setAutoCommit(true).awaitFirstOrNull()
                    replacedH2Level?.let { setH2Level(connection, it) }
                    true
                } ?: run {
                    connection.abandon()
                    throw cleanupTimeoutException()
                }
            }
        } catch (cleanup: Throwable) {
            if (failure == null) throw cleanup
            if (failure !== cleanup) failure.addSuppressed(cleanup)
        }
        return outcome.getOrThrow()
    }

    private fun cleanupTimeoutException() = R2dbcTimeoutException("The connection did not finish its cleanup within ${database.cleanupTimeout}")

    /** Cancelling the wait does not undo a commit that the database already received, so only the deadline can end it. */
    private suspend fun commit(connection: Connection): Unit = withContext(NonCancellable) {
        val timeout = database.commitTimeout
        if (timeout == null) {
            connection.commitTransaction().awaitFirstOrNull()
        } else {
            withTimeoutOrNull(timeout) { connection.commitTransaction().awaitFirstOrNull(); true } ?: run {
                connection.abandon()
                throw UnknownCommitOutcomeException(timeout)
            }
        }
    }

    /** The H2 driver does not apply isolation levels to the session. Set the level with SQL and return the one it replaced. */
    private suspend fun replaceH2Level(connection: Connection, level: String): String? {
        val previous = Query(this, "SELECT ISOLATION_LEVEL FROM INFORMATION_SCHEMA.SESSIONS WHERE SESSION_ID = SESSION_ID()", connection)
            .mapTo<String>().one()
        if (previous == level) return null
        setH2Level(connection, level)
        return previous
    }

    private suspend fun setH2Level(connection: Connection, level: String) {
        Query(this, "SET SESSION CHARACTERISTICS AS TRANSACTION ISOLATION LEVEL $level", connection).execute()
    }

    /**
     * Opens a session that runs all its queries and transactions on one connection, and ends it when [block] returns.
     * Inside a transaction on this database, the session uses the connection of that transaction.
     * If [block] leaves a transaction open that it started with SQL, rolls it back.
     * A release failure propagates after success and is suppressed on a failure from [block].
     * After a query that did not finish, the connection returns to the pool in the background once the database answers.
     */
    public suspend fun <T> withSession(block: suspend (DatabaseSession) -> T): T = borrow(ownTransactions = true) { connection ->
        val session = DatabaseSession(this, connection)
        try {
            block(session)
        } finally {
            session.close()
        }
    }

    /**
     * Uses the active transaction's connection, or borrows a connection until [block] returns.
     * Use the supplied connection for all session-scoped work. Leave closing it to this client.
     * Inside [transactional], the surrounding transaction owns commit and rollback.
     * A release failure propagates after success and is suppressed on a failure from [block].
     * After a cancellation or an incomplete flow collection, the connection returns to the pool in the background once the database answers.
     * The client cannot see a cancelled driver statement if [block] handles the cancellation. Let the exception leave [block].
     */
    // TODO: Remove in 1.8.0 or later (#251).
    @Deprecated(
        message = "Use withSession instead. withConnection is scheduled for removal in vaxcer 1.8.0 or later.",
        replaceWith = ReplaceWith("withSession(block)"),
        level = DeprecationLevel.WARNING,
    )
    public suspend fun <T> withConnection(block: suspend (Connection) -> T): T = borrow(ownTransactions = true, block)

    /** Set [ownTransactions] if [block] can leave a transaction open that this client did not start. */
    internal suspend fun <T> borrow(ownTransactions: Boolean = false, block: suspend (Connection) -> T): T {
        boundConnection()?.let { return block(it) }
        val connection = database.connections.borrowConnection()
        val outcome = runCatching { block(connection) }
        val interrupted = outcome.exceptionOrNull()?.isInterruption() == true || connection.isInterrupted()
        if (interrupted || connection.isAbandoned()) {
            // The driver can still wait for the database, so the caller does not wait for the release.
            releaseWhenIdle(connection)
            return outcome.getOrThrow()
        }
        try {
            // A cancelled caller leaves withContext with an exception, so keep the rollback and the release in one block.
            withContext(connectionCleanup) {
                if (ownTransactions && !rollbackOpenTransaction(connection).timeout(database.cleanupTimeout.toJavaDuration(), Mono.just(false)).awaitSingle()) {
                    connection.abandon()
                    releaseWhenIdle(connection)
                    throw cleanupTimeoutException()
                }
                connection.close().awaitFirstOrNull()
            }
        } catch (cleanup: Throwable) {
            val failure = outcome.exceptionOrNull() ?: throw cleanup
            if (failure !== cleanup) failure.addSuppressed(cleanup)
        }
        return outcome.getOrThrow()
    }

    /** Returns the connection to the pool once it answers. If it does not answer in time, the pool discards it. */
    private fun releaseWhenIdle(connection: Connection) {
        val idle = if (connection.isAbandoned()) Mono.just(false) else Mono.defer { Mono.from(connection.validate(ValidationDepth.REMOTE)) }
            .flatMap { valid -> if (valid) rollbackOpenTransaction(connection) else Mono.just(false) }
            .timeout(database.cleanupTimeout.toJavaDuration())
            .onErrorReturn(false)
            .defaultIfEmpty(false)
        idle.flatMap {
            if (it) connection.clearInterruption() else connection.abandon()
            Mono.from(connection.close())
        }.subscribe({}, { failure ->
            LoggerFactory.getLogger(DatabaseClient::class.java).warn("Failed to release a connection after an interrupted operation", failure)
        })
    }

    /**
     * Rolls back before the release because the pool waits for its own rollback without a limit.
     * Ignores a rollback error, as the pool does.
     */
    private fun rollbackOpenTransaction(connection: Connection): Mono<Boolean> =
        Mono.defer { Mono.from(connection.rollbackTransaction()) }.thenReturn(true).onErrorReturn(true)

    private fun definition(isolation: IsolationLevel?, readOnly: Boolean) = object : TransactionDefinition {
        @Suppress("UNCHECKED_CAST")
        override fun <T : Any?> getAttribute(option: Option<T>): T? = when (option) {
            TransactionDefinition.ISOLATION_LEVEL -> isolation as T?
            TransactionDefinition.READ_ONLY -> (if (readOnly) true else null) as T?
            else -> null
        }
    }

    private class TransactionContext(val bindings: Map<Database, Binding>) :
        AbstractCoroutineContextElement(TransactionContext), TransactionElement {
        companion object Key : CoroutineContext.Key<TransactionContext>
    }

    private class Binding(val connection: Connection, val events: PendingEvents?)
}

/** SQL and parameter bindings for a single execution. */
public class Query @JvmOverloads internal constructor(
    private val client: DatabaseClient,
    private val sql: String,
    private val connection: Connection? = null,
    parsed: NamedSql? = null,
) {
    private var session: DatabaseSession? = null

    internal constructor(client: DatabaseClient, sql: String, session: DatabaseSession) : this(client, sql) {
        this.session = session
    }

    private val named by lazy { parsed ?: NamedSql(sql, client.dialect) }
    private val namedBindings = LinkedHashMap<String, NamedSql.Binding>()
    private val indexedBindings = LinkedHashMap<Int, NamedSql.Binding>()

    /** Binds a value. Collections expand into placeholders for `IN (:ids)`. Enums bind by name. */
    public fun bind(name: String, value: Any): Query = bindNamed(name, NamedSql.Binding.Value(value))

    /**
     * Binds one driver-native marker at a zero-based [index]. The driver receives the original SQL and each array
     * as a single argument. Enums bind by name and [SqlJson] binds as text. Specify any JSON cast in the SQL.
     */
    public fun bind(index: Int, value: Any): Query = bindIndexed(index, NamedSql.Binding.Value(value))

    /** Binds one column value, including a driver-supported SQL array. */
    internal fun bindColumn(name: String, value: Any?, type: KClass<*>): Query =
        if (value == null) bindNull(name, type) else bindNamed(name, NamedSql.Binding.Value(value, expandCollections = false))

    /** Binds SQL NULL with the [type] the driver needs. */
    public fun bindNull(name: String, type: KClass<*>): Query = bindNamed(name, NamedSql.Binding.Null(type.javaObjectType))

    /** Binds a typed SQL NULL at a zero-based [index]. Enum and [SqlJson] types bind as strings. */
    public fun bindNull(index: Int, type: KClass<*>): Query = bindIndexed(index, NamedSql.Binding.Null(type.javaObjectType))

    /** Binds a value that can be null. */
    public inline fun <reified T : Any> bindNullable(name: String, value: T?): Query =
        if (value == null) bindNull(name, T::class) else bind(name, value)

    /** Binds a nullable value at a zero-based [index]. */
    public inline fun <reified T : Any> bindNullable(index: Int, value: T?): Query =
        if (value == null) bindNull(index, T::class) else bind(index, value)

    private fun bindNamed(name: String, binding: NamedSql.Binding): Query = apply {
        require(indexedBindings.isEmpty()) { MIXED_BINDINGS }
        namedBindings[name] = binding
    }

    private fun bindIndexed(index: Int, binding: NamedSql.Binding): Query = apply {
        require(index >= 0) { "SQL parameter index must be nonnegative: $index" }
        require(namedBindings.isEmpty()) { MIXED_BINDINGS }
        indexedBindings[index] = binding
    }

    public fun <T : Any> map(mapper: RowMapper<T>): MappedQuery<T> = MappedQuery(this, mapper)

    /** Maps columns by constructor parameter name for data classes, or reads the first column for scalar types. */
    public fun <T : Any> mapTo(type: KClass<T>): MappedQuery<T> = MappedQuery(this, RowMappers.forType(type))

    public inline fun <reified T : Any> mapTo(): MappedQuery<T> = mapTo(T::class)

    /** Executes an INSERT, UPDATE, or DELETE and returns the number of affected rows. */
    public suspend fun execute(): Long = withConnection { connection ->
        // Drivers such as PostgreSQL can omit the row count for DDL. Treat a missing count as zero.
        statement(connection).execute().asFlow().fold(0L) { total, result -> total + (result.rowsUpdated.awaitFirstOrNull() ?: 0L) }
    }

    /** Executes an INSERT and returns the database-generated key. */
    public suspend fun <K : Any> executeReturningKey(column: String, type: KClass<K>): K = withConnection { connection ->
        val statement = statement(connection).returnGeneratedValues(column)
        val inTransaction = client.isInTransaction()
        var key: K? = null
        statement.execute().asFlow().collect { result ->
            result.map { row, metadata ->
                beforeLastRow(connection, inTransaction) { Row(row, metadata).getOrNull(0, type) ?: NO_KEY }
            }.asFlow().collect { value ->
                @Suppress("UNCHECKED_CAST")
                if (key == null && value !== NO_KEY) key = value as K
            }
        }
        key ?: throw IllegalStateException("The database returned no generated key for '$column'")
    }

    public suspend inline fun <reified K : Any> executeReturningKey(column: String = "id"): K = executeReturningKey(column, K::class)

    internal fun <T : Any> rows(mapper: RowMapper<T>): Flow<T> = flow {
        withConnection { connection ->
            val inTransaction = client.isInTransaction()
            statement(connection).execute().asFlow().collect { result ->
                result.mapRows(mapper, connection, inTransaction).asFlow().collect { beforeLastRow(connection, inTransaction) { emit(it) } }
            }
        }
    }

    /**
     * Collects up to [limit] rows on the driver thread, so the caller resumes only once.
     * Requests them before the query starts. r2dbc-postgresql 1.1.3 and 1.1.4 can lose a later request from another thread, and the query then never ends.
     */
    internal suspend fun <T : Any> list(mapper: RowMapper<T>, limit: Long = Long.MAX_VALUE): List<T> = withConnection { connection ->
        val inTransaction = client.isInTransaction()
        val rows = Flux.from(statement(connection).execute())
            .concatMap { it.mapRows(mapper, connection, inTransaction) }
            .take(limit)
            .collectList()
            .awaitSingle()
        if (rows.size >= limit) markUnfinished(connection, inTransaction)
        rows
    }

    private fun <T : Any> Result.mapRows(mapper: RowMapper<T>, connection: Connection, inTransaction: Boolean): Publisher<T> {
        // Drivers pass the same metadata for every row of a result. Resolve the column names once.
        var described: RowMetadata? = null
        lateinit var columns: RowColumns
        return map { row, metadata ->
            if (metadata !== described) {
                columns = RowColumns(metadata)
                described = metadata
            }
            beforeLastRow(connection, inTransaction) { mapper.map(Row(row, columns)) }
        }
    }

    private suspend fun <T> withConnection(block: suspend (Connection) -> T): T {
        val connection = session?.connection() ?: connection ?: return client.borrow { track(it, block) }
        val active = client.boundConnection()
        check(active == null || active === connection) { "A different transaction is already active for this database" }
        return track(connection, block)
    }

    private suspend fun <T> track(connection: Connection, block: suspend (Connection) -> T): T =
        runCatching { block(connection) }
            .onFailure { if (it.leavesCommandRunning()) markUnfinished(connection, client.isInTransaction()) }
            .getOrThrow()

    /** Rows can remain when reading or collecting a row fails, even with a driver exception. */
    private inline fun <T> beforeLastRow(connection: Connection, inTransaction: Boolean, block: () -> T): T =
        try {
            block()
        } catch (e: Throwable) {
            markUnfinished(connection, inTransaction)
            throw e
        }

    /** Inside a transaction, the commit or rollback already waits for the query. */
    private fun markUnfinished(connection: Connection, inTransaction: Boolean) {
        if (!inTransaction) connection.markInterrupted()
    }

    private fun statement(connection: Connection): Statement {
        if (indexedBindings.isNotEmpty()) {
            return connection.createStatement(sql).apply {
                indexedBindings.forEach { (index, binding) -> bindArgument(index, binding) }
            }
        }
        val rendered = named.render(namedBindings)
        return connection.createStatement(rendered.sql).apply {
            rendered.arguments.forEachIndexed { index, binding -> bindArgument(index, binding) }
        }
    }

    private fun Statement.bindArgument(index: Int, binding: NamedSql.Binding) {
        when (binding) {
            is NamedSql.Binding.Value -> bind(index, binding.value)
            is NamedSql.Binding.Null -> bindNull(index, binding.type)
        }
    }

    override fun toString(): String = sql

    private companion object {
        const val MIXED_BINDINGS = "Use either named or indexed SQL parameter bindings in a query"
        val NO_KEY = Any()
    }
}

public class MappedQuery<T : Any> internal constructor(
    private val query: Query,
    private val mapper: RowMapper<T>,
) {
    /** Streams the rows and holds the connection until collection ends. */
    public fun flow(): Flow<T> = query.rows(mapper)

    public suspend fun list(): List<T> = query.list(mapper)

    public suspend fun oneOrNull(): T? {
        val rows = query.list(mapper, limit = 2)
        check(rows.size <= 1) { "Expected at most one row but found multiple rows: $query" }
        return rows.firstOrNull()
    }

    public suspend fun one(): T = oneOrNull() ?: throw NoSuchElementException("Query returned no rows: $query")
}
