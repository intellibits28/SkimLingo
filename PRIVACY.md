# Privacy

SkimLingo performs text translation locally on the phone with the imported VoxNexus MT model. The app requests neither network access nor microphone access and includes no account, analytics or advertising service.

## Text and model files

- Text typed or pasted into the app and its translation are held in the active app state. The app does not intentionally save them as files or send them to a service.
- The last language pair and theme are kept in app preferences.
- A model selected through Android's system file picker is checked and copied into the app's private, non-backed-up storage. The original file is not modified. Uninstalling the app removes its private copy.
- The app does not download models. The user may open the model or license links in an external browser; that browser is governed by its own privacy practices.

## Permissions and clipboard

The app does not request `INTERNET` or `RECORD_AUDIO`. It reads clipboard contents only when Paste is selected and writes a translation only when Copy is selected. AndroidX may include an app-private permission for internal broadcasts; it does not grant network, microphone or shared-storage access.

## Development builds

Debug builds can read a model placed in the app's external files directory and accept test cases through an explicit debug activity command. These development hooks are not available in release builds. Test-case output is written to the Android system log by the debug hook; do not use private text in those fixtures.

For security issues, see [SECURITY.md](SECURITY.md).
