# SkimLingo

Personal, lightweight, offline Android text translator based on
VoxNexus-MT-0.6B. Fork of VoxNexusAI/voxnexus-mt-android (MIT).

M1 scope:

- App label SkimLingo with its own icon.
- Remove ASR/speech input and the microphone permission.
- Keep on-device model import; the GGUF model is never bundled
  in the APK or committed to this repository.
- One text box, source language selectable from the model
  languages, target Myanmar or English.
- About screen keeps LICENSE / NOTICE / GEMMA_TERMS and
  "Powered by VoxNexus".

Later milestones add EPUB translation. CI builds debug and
release APKs and uploads them as artifacts.

Current scope: text translation only. EPUB import and translation are
not implemented. Models are imported by the user and are not bundled
in CI APKs or committed to this repository.

The M1 debug APK workflow and CI workflow build on GitHub Actions.
Device testing is required to verify model import and translation quality.
