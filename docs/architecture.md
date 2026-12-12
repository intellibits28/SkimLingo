# Architecture

```text
Compose UI (ui/screens)           TranslateViewModel             EngineRepository
Home, language picker,   <---->   input, pair, result,   ---->  ModelStore: import/find GGUF
About, licenses                    debug test hook                   NativeBackend
                                         |                               |
                                         v                               v
                                    Translator ---- TranslationBackend ---- JNI
                                                                           |
                                                               voxnexus-mt.cpp / ggml
```

## Native build and JNI bridge

`app/src/main/cpp/CMakeLists.txt` adds the `third_party/voxnexus-mt.cpp` submodule with its Android shared-library recipe. Gradle builds `voxnexus_mt_jni` and the seven arm64 CPU variants; the best available variant is loaded at runtime. Native libraries use 16 KB page alignment and are extracted so ggml can load CPU backends from the app's native library directory.

`engine/NativeBridge.kt` is the Kotlin binding for `app/src/main/cpp/voxnexus_mt_jni.cpp`. On the first native initialization, JNI loads the ggml CPU backends from the app's `nativeLibraryDir`, then opens the model by path. `JNI_OnLoad` resolves the Java classes and methods used by native code; `app/proguard-rules.pro` keeps those JNI references from R8. Text is converted with explicit UTF-8 byte arrays so characters outside the basic multilingual plane are preserved. Native model and inference errors are mapped to `VoxNexusMtException`. The engine's stderr and ggml log messages are routed to Android logcat.

## Translation

`engine/Translator.kt` runs engine calls on one single-thread dispatcher so calls do not overlap. It normalizes CRLF and CR line endings to LF, preserves blank lines and line breaks, and translates each nonblank line independently. It first submits the whole line. Only an `INPUT_TOO_LONG` response triggers sentence splitting; sentences over 200 characters are then split into chunks, preferring spaces. Translated pieces are joined with no separator for Chinese, Japanese, Thai, Lao, Khmer, and Myanmar, and with a space for all other target languages. Partial output is streamed while a piece is generating. If a later piece fails, completed pieces remain in the returned text; cancellation returns the text emitted so far and marks the result cancelled. `TranslationBackend` allows JVM tests to exercise this logic without loading a native model.

Cancellation sets the translator's stop flag and calls the backend's native cancel method. The streaming callback checks the stop flag and returns false to stop generation. A cancelled result carries the available partial text and its cancelled state. The UI uses the same translation action to start or stop inference.

Target-language choices are the intersection of the model's languages and `my` / `en`. All model-supported languages remain available as source choices. A reverse pair is available only when the selected source can also be a permitted target.

## Model import

`model/ModelStore.kt` checks for a debug-only pushed model first, then an imported model, then an optional model asset supplied by build configuration. Release builds do not load the pushed file. Android's system document picker supplies the import URI. Import checks the four-byte GGUF magic, copies through a temporary file into private storage, checks available space for known-size sources using a 64 MiB margin, and verifies the copied size when Android supplies a source size. This does not prove that the engine supports the model. The native engine opens the private file by path.

Import writes to the same private imported-model path, replacing the earlier imported copy after a successful copy. EngineRepository serializes model loads. It exposes preparing/importing, loading, ready, no-model, and failed states. After preparing a replacement, it closes the current backend before opening the new one so both models do not need to remain loaded in memory. A failure during import preparation can leave the current ready model active; a failure after the old backend has been closed reports a failed state and does not guarantee the old model remains usable. After a successful open, the repository attempts a short warm-up translation when English and another model language are available; thrown warm-up exceptions are logged as warnings, and cancellation propagates.

The M1/M1.1 GitHub Actions builds explicitly use `-PvoxnexusMt.model=`. Their APKs must not contain a `.gguf` file. Models are imported by the user through the system picker and must never be committed. Termux is not used for APK or native builds.

## UI and test hook

The Compose screens are hosted by `MainActivity` and use state from `TranslateViewModel`. Test tags are exposed to UI automation as resource identifiers. Debug builds accept `am start -n ai.skimlingo.app/ai.voxnexus.mt.demo.MainActivity --es vnmt.cases <file>`; the test file must be in the app's external files directory. Each row runs through the same translation path as the Translate button.

EPUB processing is not part of the current app. EPUB remains a future milestone; this architecture does not implement or imply any EPUB support.
