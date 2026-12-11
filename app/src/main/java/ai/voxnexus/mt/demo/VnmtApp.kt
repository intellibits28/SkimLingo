package ai.voxnexus.mt.demo

import ai.voxnexus.mt.demo.engine.EngineRepository
import android.app.Application

/** Holds the engine for the life of the process, so screens and rotations never reload the model. */
class VnmtApp : Application() {
    val engine: EngineRepository by lazy { EngineRepository(this) }
}
