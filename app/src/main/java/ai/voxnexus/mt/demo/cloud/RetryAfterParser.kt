package ai.voxnexus.mt.demo.cloud

/**
 * Cloud Reliability D4: Retry-After handling. Waits up to the 60s
 * cap may be paced; anything longer (or unparseable) pauses the job
 * for an explicit user resume instead of waiting automatically.
 * Note: the current transport response carries no headers, so no
 * header reaches this parser yet; see staging report. The parser
 * is wired at the pause-construction seam for when a header source
 * is authorized.
 */
object RetryAfterParser {
    const val CAP_SECONDS = 60L

    sealed interface Result {
        data class Wait(val seconds: Long) : Result
        data object Pause : Result
    }

    fun parse(header: String?): Result {
        val seconds = header?.trim()?.toLongOrNull() ?: return Result.Pause
        if (seconds < 0) return Result.Pause
        return if (seconds > CAP_SECONDS) Result.Pause else Result.Wait(seconds)
    }
}
