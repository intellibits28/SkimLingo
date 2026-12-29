package ai.voxnexus.mt.demo.ui

/**
 * Web pages the app links to, written without the scheme as they are shown; VoxLinkText and BYOK onboarding open
 * them over https in the user's external browser.
 */
object Links {
    /** Hugging Face repository with VoxNexus-MT-0.6B-Q4_0.gguf (sign-in and license acceptance needed to download). */
    const val MODEL = "huggingface.co/voxnexusai/VoxNexus-MT-0.6B-GGUF"
    const val MODEL_URL = "https://$MODEL"
    const val MODEL_LICENSE = "$MODEL/blob/main/LICENSE"
    const val GEMMA_TERMS = "gemma.ai/resources/terms"
    const val GEMMA_POLICY = "gemma.ai/resources/prohibited-use"

    /** Provider API key consoles for Cloud Mode (BYOK); CUSTOM endpoints intentionally have no hardcoded host. */
    const val GEMINI_API_KEY = "aistudio.google.com/apikey"
    const val GEMINI_API_KEY_URL = "https://$GEMINI_API_KEY"
    const val OPENAI_API_KEY = "platform.openai.com/api-keys"
    const val OPENAI_API_KEY_URL = "https://$OPENAI_API_KEY"
    const val OPENROUTER_API_KEY = "openrouter.ai/keys"
    const val OPENROUTER_API_KEY_URL = "https://$OPENROUTER_API_KEY"
}
