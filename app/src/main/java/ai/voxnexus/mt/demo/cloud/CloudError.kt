package ai.voxnexus.mt.demo.cloud

/**
 * WP-01 Cloud error taxonomy (Recovery B). Types only: no transport, no
 * retry logic. No type implies provider acceptance, and cancellation is
 * nowhere represented as zero-charge proof.
 */
sealed class CloudError {
    /** Sanitized message: never contains credentials or raw user input. */
    abstract val safeMessage: String
}

/**
 * Evidence that a provider definitively rejected a request and did not
 * accept it for processing.
 *
 * Restricted construction: there is no public constructor or public
 * factory. The only construction path is the module-internal evidence
 * factory below, which a future adapter (WP-04) may call only with
 * documented, adapter-verified provider rejection semantics plus the
 * adapter/provider identity that verified it. Transport exceptions,
 * timeouts, connection resets, interrupted/lost responses, and HTTP status
 * codes alone NEVER establish verified rejection and are not accepted
 * inputs to the factory.
 *
 * Trust boundary, stated honestly: WP-01 lives in the existing single app
 * module, where Kotlin `internal` is module-wide and does NOT restrict
 * access exclusively to future adapter code. The boundary is therefore a
 * module-level convention supported by restricted API design, tests,
 * documentation, and code review. Tests can verify the absence of a public
 * construction path; they cannot prove only adapter code calls the
 * module-internal factory. Stronger compiler-enforced isolation may be
 * reconsidered if adapters later move to a separate module; that is not
 * part of WP-01.
 */
class VerifiedRejection private constructor(
    val providerId: ProviderId,
    val adapterVersion: String,
    val rejectionCode: String,
) {
    override fun equals(other: Any?): Boolean =
        other is VerifiedRejection &&
            providerId == other.providerId &&
            adapterVersion == other.adapterVersion &&
            rejectionCode == other.rejectionCode

    override fun hashCode(): Int {
        var result = providerId.hashCode()
        result = 31 * result + adapterVersion.hashCode()
        result = 31 * result + rejectionCode.hashCode()
        return result
    }

    override fun toString(): String =
        "VerifiedRejection(providerId=$providerId, adapterVersion=$adapterVersion, " +
            "rejectionCode=$rejectionCode)"

    companion object {
        /**
         * Adapter-internal evidence factory (WP-04). Callers must already
         * have established, from documented provider semantics, that the
         * request was rejected and not accepted for processing. No
         * transport exception, timeout, reset, interrupted/lost response,
         * or HTTP status code is an accepted input here.
         */
        internal fun fromDocumentedAdapterEvidence(
            providerId: ProviderId,
            adapterVersion: String,
            rejectionCode: String,
        ): VerifiedRejection {
            require(adapterVersion.isNotBlank()) { "adapterVersion must not be blank" }
            require(rejectionCode.isNotBlank()) { "rejectionCode must not be blank" }
            return VerifiedRejection(providerId, adapterVersion, rejectionCode)
        }
    }
}

/**
 * A definitive, verified rejection. Constructible only with a
 * [VerifiedRejection] evidence value.
 */
data class ExplicitError(val rejection: VerifiedRejection) : CloudError() {
    override val safeMessage: String
        get() = "Cloud provider rejected the request (${rejection.rejectionCode})."
}

/** Ways a dispatched request's outcome can be ambiguous. */
enum class AmbiguousOutcomeKind {
    TIMEOUT,
    CONNECTION_RESET,
    INTERRUPTED_RESPONSE,
    RESPONSE_LOST,
    CRASH_AFTER_SUBMITTING,
}

/**
 * Ambiguous outcome after dispatch may have begun. Carries no retry
 * permission; retry policy (explicit user confirmation, duplicate-charge
 * warning, linked new record) belongs to WP-03/WP-09.
 */
data class OutcomeUnknown(val kind: AmbiguousOutcomeKind) : CloudError() {
    override val safeMessage: String
        get() = "Cloud request outcome is unknown ($kind); it may have been processed."

    companion object {
        /** Every ambiguous kind maps to [OutcomeUnknown] and nothing else. */
        fun fromAmbiguous(kind: AmbiguousOutcomeKind): OutcomeUnknown = OutcomeUnknown(kind)
    }
}

enum class ConfigurationErrorKind {
    UNKNOWN_PROVIDER,
    INVALID_ENDPOINT,
    INCOMPLETE_CONFIGURATION,
}

/**
 * Unknown provider, invalid endpoint, or incomplete Cloud configuration.
 * Surfaces as a Cloud setup/error state; never a Local Mode fallback
 * (D-03, P-12).
 */
data class ConfigurationError(
    val kind: ConfigurationErrorKind,
    override val safeMessage: String,
) : CloudError()

/** Throwable carrier so [ConfigurationError] can travel in a [Result]. */
class CloudConfigurationException(val error: ConfigurationError) :
    IllegalArgumentException(error.safeMessage)
