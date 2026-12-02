package com.shutterstar.agenthub.environment.skills.sync.model

/**
 * Who appears to be managing a target, distinct from whether its *content* matches canonical. The target
 * observer assigns [AGENTHUB] (a verified managed-target record), [MANUAL] (something else occupies the path),
 * [NATIVE] (the agent reads the shared source directly, so there is no per-agent path to own) or [UNKNOWN]
 * (nothing to attribute, or the observation failed). [EXTERNAL] is never assigned yet: there is no concrete
 * third-party manager signature to recognize, and a guessed one would only look like detection.
 */
enum class SyncOwner {
    AGENTHUB,
    EXTERNAL,
    MANUAL,
    NATIVE,
    UNKNOWN,
}
