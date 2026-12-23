package ai.voxnexus.mt.demo.cloud

import java.lang.reflect.Modifier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudErrorTest {

    @Test
    fun explicitErrorRequiresVerifiedRejection() {
        val constructor = ExplicitError::class.java.constructors.single()
        assertEquals(listOf(VerifiedRejection::class.java), constructor.parameterTypes.toList())
        val rejection = VerifiedRejection.fromDocumentedAdapterEvidence(
            providerId = ProviderId("example-provider"),
            adapterVersion = "adapter-1",
            rejectionCode = "invalid_request",
        )
        val error: CloudError = ExplicitError(rejection)
        assertTrue(error.safeMessage.contains("invalid_request"))
    }

    @Test
    fun verifiedRejectionHasNoPublicConstructionPath() {
        // No public constructor.
        // Exclude the synthetic public constructor Kotlin generates for
        // companion access to the private constructor.
        assertTrue(
            VerifiedRejection::class.java.constructors.none { !it.isSynthetic },
        )
        // No public factory method on the type itself. (The evidence
        // factory is module-internal; tests cannot prove only adapter code
        // calls it -- that boundary is convention + review, per Scope
        // Freeze Section 7.)
        val publicFactories = VerifiedRejection::class.java.declaredMethods.filter {
            Modifier.isPublic(it.modifiers) && !it.isSynthetic && Modifier.isStatic(it.modifiers) &&
                VerifiedRejection::class.java.isAssignableFrom(it.returnType)
        }
        assertTrue(publicFactories.isEmpty())
        // No factory accepts a transport exception, timeout, or HTTP status.
        val companionMethods = VerifiedRejection.Companion::class.java.declaredMethods
        assertTrue(
            companionMethods.filter { !it.isSynthetic }.none { method ->
                method.parameterTypes.any { type ->
                    Throwable::class.java.isAssignableFrom(type) ||
                        type == Int::class.javaPrimitiveType ||
                        type == Long::class.javaPrimitiveType
                }
            },
        )
    }

    @Test
    fun ambiguousKindsMapToOutcomeUnknownOnly() {
        for (kind in AmbiguousOutcomeKind.values()) {
            val error: CloudError = OutcomeUnknown.fromAmbiguous(kind)
            assertTrue(error is OutcomeUnknown)
            assertEquals(kind, (error as OutcomeUnknown).kind)
        }
    }

    @Test
    fun configurationErrorKindsAndSanitizedMessage() {
        val error = ConfigurationError(
            ConfigurationErrorKind.INCOMPLETE_CONFIGURATION,
            "Cloud configuration is incomplete.",
        )
        assertEquals(ConfigurationErrorKind.INCOMPLETE_CONFIGURATION, error.kind)
        val wrapped = CloudConfigurationException(error)
        assertEquals(error, wrapped.error)
        assertEquals(error.safeMessage, wrapped.message)
    }

    @Test
    fun verifiedRejectionFactoryValidatesEvidenceIdentity() {
        assertTrue(
            runCatching {
                VerifiedRejection.fromDocumentedAdapterEvidence(
                    ProviderId("example-provider"), "", "invalid_request",
                )
            }.isFailure,
        )
        assertTrue(
            runCatching {
                VerifiedRejection.fromDocumentedAdapterEvidence(
                    ProviderId("example-provider"), "adapter-1", "",
                )
            }.isFailure,
        )
    }
}
