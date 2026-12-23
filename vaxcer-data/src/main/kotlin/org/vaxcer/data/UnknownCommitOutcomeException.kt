package org.vaxcer.data

import kotlin.time.Duration

/**
 * The database did not acknowledge a commit within `vaxcer.data.datasource.commit-timeout`.
 * The changes may or may not be saved. Check the outcome before running the transaction again.
 */
public class UnknownCommitOutcomeException internal constructor(timeout: Duration) : RuntimeException(
    "The database did not acknowledge the commit within $timeout, so its outcome is unknown. " +
        "Check whether the changes were saved before retrying. Discard the connection if you supplied your own",
)
