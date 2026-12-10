# SkimLingo

Personal, lightweight, offline Android e-book translator based on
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

Status: Actions enabled on the fork; this commit triggers the
first CI build.
