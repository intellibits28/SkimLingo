package ai.voxnexus.mt.demo

import ai.voxnexus.mt.demo.engine.EngineRepository
import ai.voxnexus.mt.demo.ui.EpubSessionRuntime
import android.app.Application

/** Holds the engine and EPUB foreground runtime for the life of the process. */
class VnmtApp : Application() {
    val engine: EngineRepository by lazy { EngineRepository(this) }
    val epubRuntime: EpubSessionRuntime by lazy { EpubSessionRuntime(this, engine) }
}
