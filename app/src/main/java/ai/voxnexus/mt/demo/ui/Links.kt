package ai.voxnexus.mt.demo.ui

/**
 * Web pages the app links to, written without the scheme as they are shown; VoxLinkText opens them over https in
 * the browser. The app itself has no network access.
 */
object Links {
    /** Hugging Face repository with VoxNexus-MT-0.6B-Q4_0.gguf (sign-in and license acceptance needed to download). */
    const val MODEL = "huggingface.co/voxnexusai/VoxNexus-MT-0.6B-GGUF"
    const val MODEL_URL = "https://$MODEL"
    const val MODEL_LICENSE = "$MODEL/blob/main/LICENSE"
    const val GEMMA_TERMS = "gemma.ai/resources/terms"
    const val GEMMA_POLICY = "gemma.ai/resources/prohibited-use"

}
