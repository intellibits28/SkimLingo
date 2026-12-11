package ai.voxnexus.mt.demo.ui.screens

import ai.voxnexus.mt.demo.R
import ai.voxnexus.mt.demo.ui.Languages
import ai.voxnexus.mt.demo.ui.components.VoxCard
import ai.voxnexus.mt.demo.ui.components.VoxPageHeader
import ai.voxnexus.mt.demo.ui.theme.LocalVox
import ai.voxnexus.mt.demo.ui.theme.VoxDimens
import ai.voxnexus.mt.demo.ui.theme.VoxType
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** A third-party component shipped in the APK and the license text bundled for it (assets/licenses/). */
data class OssComponent(val name: String, val license: String, val file: String)

/** Everything in the APK besides the app itself; the texts are copied in by the prepareLicenses Gradle task. */
val OSS_COMPONENTS = listOf(
    OssComponent("VoxNexus MT for Android", "MIT License", "voxnexus-mt-android.txt"),
    OssComponent("voxnexus-mt.cpp, llama.cpp and ggml", "MIT License", "voxnexus-mt-cpp.txt"),
    OssComponent(
        "Code in ggml and llama.cpp from YaRN, ggllm.cpp, FP16, Arm Optimized Routines and OpenVINO",
        "MIT License, Apache License 2.0",
        "ggml-third-party.txt",
    ),
    OssComponent("Android Jetpack (AndroidX), Jetpack Compose and Material 3", "Apache License 2.0", "Apache-2.0.txt"),
    OssComponent(
        "Kotlin standard library, kotlinx.coroutines and kotlinx.serialization",
        "Apache License 2.0",
        "Apache-2.0.txt",
    ),
    OssComponent("Guava ListenableFuture, JetBrains Java Annotations and JSpecify", "Apache License 2.0", "Apache-2.0.txt"),
    OssComponent("Material Icons", "Apache License 2.0", "Apache-2.0.txt"),
    OssComponent("LLVM libc++ (libc++_shared.so)", "Apache License 2.0 with LLVM Exceptions", "LLVM-Apache-2.0-with-LLVM-exceptions.txt"),
    OssComponent("Noto Serif CJK (subset, titles)", "SIL Open Font License 1.1", "NotoSerifCJK-OFL.txt"),
)

/**
 * The terms that come with a model bundled at build time, copied from the model repository into assets/models/ by
 * the prepareModelAsset Gradle task (VoxNexus MT Community License 1.0, section 5.1). Shown only when present.
 */
val MODEL_TERMS = listOf(
    OssComponent("Bundled model: license", "VoxNexus MT Community License 1.0", "LICENSE"),
    OssComponent("Bundled model: notice", "NOTICE of the model repository", "NOTICE"),
    OssComponent("Bundled model: Gemma", "Gemma Terms of Use", "GEMMA_TERMS"),
)

@Composable
fun LicensesScreen(onBack: () -> Unit) {
    val c = LocalVox.current
    var open by rememberSaveable { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    // (component, asset path of its text, or the absolute path of a file)
    val entries = remember {
        val bundled = runCatching { context.assets.list("models")?.toSet() }.getOrNull().orEmpty()
        OSS_COMPONENTS.map { it to "licenses/${it.file}" } +
            MODEL_TERMS.filter { it.file in bundled }.map { it to "models/${it.file}" }
    }
    Column(
        Modifier
            .fillMaxSize()
            .padding(horizontal = VoxDimens.pageHorizontal, vertical = VoxDimens.pageVertical)
            .testTag("vnmt.licensesPage"),
    ) {
        VoxPageHeader(stringResource(R.string.licenses), stringResource(R.string.back), onBack)
        Text(stringResource(R.string.licenses_intro), Modifier.padding(bottom = 16.dp), style = VoxType.subtitle, color = c.muted)
        LazyColumn(Modifier.fillMaxSize()) {
            items(entries, key = { it.first.name }) { (comp, path) ->
                VoxCard(Modifier.fillMaxWidth().padding(bottom = 12.dp), padding = 0.dp) {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = VoxDimens.touch)
                            .clickable(role = Role.Button) { open = if (open == comp.name) null else comp.name }
                            .padding(horizontal = VoxDimens.cardPadding, vertical = 14.dp),
                    ) {
                        Text(comp.name, style = VoxType.body, color = c.ink)
                        Text(comp.license, style = VoxType.caption, color = c.primaryText)
                    }
                    if (open == comp.name) {
                        LicenseText(path)
                    }
                }
            }
            item { Spacer(Modifier.height(8.dp)) }
        }
    }
}

@Composable
private fun LicenseText(path: String) {
    val c = LocalVox.current
    val context = LocalContext.current
    val text = remember(path) {
        runCatching {
            if (path.startsWith("/")) java.io.File(path).readText()
            else context.assets.open(path).use { it.readBytes().decodeToString() }
        }
            .getOrElse { "$path is missing from this build." }
    }
    Text(
        text,
        Modifier.padding(start = VoxDimens.cardPadding, end = VoxDimens.cardPadding, bottom = 16.dp),
        style = VoxType.caption.copy(fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 16.sp),
        color = c.muted,
    )
}
