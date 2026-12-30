# SkimLingo

> ဘာသာစကား / Language: **မြန်မာ (Burmese)** | [English (README.md)](README.md)

**SkimLingo** (`ai.skimlingo.app`) သည် Android (`Android 9 / minSdk 28` နှင့်အထက်၊ `arm64-v8a`) စက်များအတွက် စာတိုနှင့် စာအုပ်ဘာသာပြန် အက်ပ်ဖြစ်ပြီး GGUF မော်ဒယ်ဖြင့် **အော့ဖ်လိုင်း Local Mode** အပြင် ရွေးချယ်အသုံးပြုနိုင်သော **ကိုယ်ပိုင် API Key ဖြင့် Cloud Mode (BYOK)** ကိုပါ ပံ့ပိုးပေးထားပါသည်။ စတင်ထည့်သွင်းချိန် မူလဘာသာစကားအတွဲမှာ **English -> Myanmar (`en -> my`)** ဖြစ်ပါသည်။

- လက်ရှိ Prerelease ထုတ်ဝေမှု - [`v0.2.0-beta.3`](https://github.com/intellibits28/SkimLingo/releases/tag/v0.2.0-beta.3) (`2026-12-29`)
- မြန်မာဘာသာ အသုံးပြုနည်း လမ်းညွှန်အပြည့်အစုံ - [docs/USER_GUIDE.my.md](docs/USER_GUIDE.my.md)
- နည်းပညာနှင့် အခြေအနေမှတ်တမ်းများ (English) - [docs/STATUS.md](docs/STATUS.md) | [docs/DECISIONS.md](docs/DECISIONS.md) | [docs/DEFERRED.md](docs/DEFERRED.md) | [docs/HANDOFF.md](docs/HANDOFF.md)

---

## ၁။ Local Mode နှင့် Cloud Mode (BYOK) နှိုင်းယှဉ်ချက်

| အချက်အလက် | Local Mode (မူလ) | Cloud Mode (ရွေးချယ်နိုင်သော BYOK) |
| --- | --- | --- |
| **လုပ်ဆောင်ပုံ** | `voxnexus-mt.cpp` နှင့် ထည့်သွင်းထားသော `.gguf` မော်ဒယ်ဖြင့် ဖုန်းပေါ်တွင်သာ လုပ်ဆောင်သည် | သင်ကိုယ်တိုင် သတ်မှတ်ထားသော `GEMINI`, `OPENAI`, `OPENROUTER`, သို့မဟုတ် `CUSTOM` (`https`) endpoint ထံ `HttpURLConnection` ဖြင့် တိုက်ရိုက်ပေးပို့သည် |
| **ကွန်ရက်အသုံးပြုမှု** | ကွန်ရက်အသုံးပြုမှု လုံးဝမရှိပါ | Provider၊ API key နှင့် ခွင့်ပြုချက် (`I understand, allow Cloud`) သတ်မှတ်ပေးမှသာ `INTERNET` ကို အသုံးပြုသည် |
| **API Key သိမ်းဆည်းမှု** | မလိုအပ်ပါ | Android Keystore / `EncryptedSharedPreferences` (`SecretKeyStore`, `android:allowBackup="false"`) ထဲတွင်သာ သိမ်းဆည်းပြီး မျက်နှာပြင်ပေါ်တွင် အပြည့်အစုံ ပြန်မပြပါ |
| **စာတိုဘာသာပြန်မှု** | Streaming ဖြင့် တစ်ချိန်တည်း ပြသပြီး `Stop` ဖြင့် ရပ်တန့်နိုင်သည် | `</thought>` / `<thought>...</thought>` စာသားအပိုများကို စစ်ထုတ်ပေးပြီး `OUTCOME_UNKNOWN` ဖြစ်ပါက အလိုအလျောက် ထပ်မပို့ပါ |
| **စာအုပ်နှင့် ဖိုင်များ (`.epub`, `.md`, `.txt`)** | စာပိုဒ်ခွဲခြင်း၊ အပူချိန်စောင့်ကြည့်ခြင်း၊ Room ဖြင့် ပြန်ဆက်ခြင်း၊ Glossary၊ QA နှင့် ဖိုင်ထုတ်ယူမှု | Local လုပ်ဆောင်ချက်အားလုံးအပြင် Cloud Book Skills (`P-05a` မူလ/ကိုယ်ပိုင် skill များ) နှင့် အပိုင်းတစ်ခုချင်း Cloud `Re-translate` |
| **အလိုအလျောက် ပြောင်းလဲခြင်း** | စက်ပေါ်တွင်သာ လုပ်ဆောင်သည် | `FallbackGuard` ဖြင့် တင်းကျပ်စွာ ပိတ်ထားသဖြင့် အခြား provider သို့မဟုတ် Local Mode သို့ အလိုအလျောက် ပြောင်းလဲမပေးပါ |

> **Cloud Quota အကြံပြုချက် -** Free-tier API key များဖြင့် စာအုပ်တစ်အုပ်လုံး (သို့မဟုတ် ညအိပ်တစ်ညလုံး) ဘာသာပြန်သည့်အခါ quota/rate-limit ကြောင့် `HTTP 429` (`RESPONSE_LOST`) သို့မဟုတ် `OUTCOME_UNKNOWN` (`cloud-outcome-unknown`) ခေတ္တရပ်မှုများ ဖြစ်ပေါ်နိုင်ခြေ များပါသည်။ အခန်းတစ်ခန်းချင်းစီ ရွေးချယ်ဘာသာပြန်ရန် အကြံပြုပြီး `Retry` နှင့် `Discard` အသုံးပြုနည်းကို [docs/USER_GUIDE.my.md](docs/USER_GUIDE.my.md) တွင် ကြည့်ရှုနိုင်ပါသည်။

---

## ၂။ Local GGUF မော်ဒယ် ဒေါင်းလုဒ်ဆွဲခြင်းနှင့် ထည့်သွင်းခြင်း

APK ဖိုင်အရွယ်အစား သေးငယ်စေရန် (`~9.1 MB`) AI မော်ဒယ်ဖိုင်ကို APK ထဲတွင် တစ်ပါတည်း ထည့်သွင်းမထားပါ။

1. ဖုန်း သို့မဟုတ် ကွန်ပျူတာဖြင့် GGUF မော်ဒယ်ဖိုင်ကို ဒေါင်းလုဒ်ဆွဲပါ -
   - မူလမော်ဒယ်နေရာ - [`voxnexusai/VoxNexus-MT-0.6B-GGUF`](https://huggingface.co/voxnexusai/VoxNexus-MT-0.6B-GGUF) (ဥပမာ `VoxNexus-MT-0.6B-Q4_0.gguf`)
2. SkimLingo ၏ **Local** စာမျက်နှာတွင် **မော်ဒယ် ထည့်သွင်းရန် (Import model)** ကို နှိပ်ပြီး ဒေါင်းလုဒ်ဆွဲထားသော `.gguf` ဖိုင်ကို ရွေးချယ်ပါ။
3. အက်ပ်က သိုလှောင်ခန်း နေရာလွတ် (`64 MB` အပို) နှင့် GGUF header ကို စစ်ဆေးပြီး အက်ပ်၏ သီးသန့် `noBackupFilesDir` ထဲသို့ ကူးယူကာ SHA-256 checksum (`ModelIntegrityVerifier`) ဖြင့် စစ်ဆေးသိမ်းဆည်းပေးပါမည်။
4. နောက်ပိုင်းတွင် စက်နေရာလွတ်စေရန် **အကြောင်းအရာ (About) -> ထည့်သွင်းထားသော မော်ဒယ်ကို ဖျက်ရန် (Delete imported model)** မှတစ်ဆင့် Cloud key များနှင့် စာအုပ်လုပ်ငန်းများ မပျက်စီးဘဲ ပြန်ဖျက်နိုင်ပါသည်။

---

## ၃။ ထည့်သွင်းခြင်းနှင့် ဗားရှင်းမြှင့်တင်ခြင်း သတိပေးချက်

- **စက်လိုအပ်ချက် -** Android 9 (`API 28`) နှင့်အထက်၊ `arm64-v8a` CPU။
- **Debug APK မှ Signed Release APK သို့ ပြောင်းလဲရာတွင် သတိပြုရန် (`allowBackup="false"`) -**
  - CI စမ်းသပ် build များ (`skimlingo-m1-debug-apk`) သည် debug signing key ကို အသုံးပြုထားပြီး [`v0.2.0-beta.3`](https://github.com/intellibits28/SkimLingo/releases/tag/v0.2.0-beta.3) နှင့် နောက်ထွက် release APK များသည် release Scheme v3 certificate ကို အသုံးပြုထားပါသည်။
  - လက်မှတ် (signing key) မတူညီပါက Android က တိုက်ရိုက် အပေါ်မှ ထပ်တင် (update) ခွင့် မပြုပါ။ ထို့ကြောင့် debug build မှ signed release build သို့ ပြောင်းတင်လိုပါက **အဟောင်းကို အရင် uninstall လုပ်ရန် လိုအပ်ပါသည်**။
  - `android:allowBackup="false"` သတ်မှတ်ထားသောကြောင့် အက်ပ်ကို uninstall လုပ်ပါက စာအုပ်ဘာသာပြန်လုပ်ငန်းများ၊ translation cache၊ ဝေါဟာရစာရင်း (Glossary)၊ ထည့်သွင်းထားသော GGUF မော်ဒယ်၊ ကိုယ်ပိုင် skill များ၊ Cloud profile များနှင့် API key များ **အားလုံး တစ်ပါတည်း ပျက်သွားပါမည်**။ Uninstall မလုပ်မီ ပြီးစီးနေသော စာအုပ်များနှင့် Glossary JSON ဖိုင်များကို အရင် export ထုတ်ထားပါ။

---

## ၄။ `v0.2.0-beta.3` ဖိုင်စစ်မှန်ကြောင်း စစ်ဆေးနည်း

ဖိုင်ကို ထည့်သွင်းမအသုံးပြုမီ `SHA256SUMS.txt` နှင့် `apksigner` လက်မှတ်ကို စစ်ဆေးနိုင်ပါသည်။

### ၁) SHA-256 Checksum စစ်ဆေးခြင်း
`SkimLingo-v0.2.0-beta.3-arm64-v8a-release.apk` နှင့် `SHA256SUMS.txt` ကို ဖိုဒါတစ်ခုတည်းတွင် ထား၍ အောက်ပါအတိုင်း စစ်ဆေးပါ -
```bash
sha256sum -c SHA256SUMS.txt --ignore-missing
```
`v0.2.0-beta.3` အတွက် မှန်ကန်သော SHA-256 တန်ဖိုးများ -
- `SkimLingo-v0.2.0-beta.3-arm64-v8a-release.apk`: `1552896c1b1d9a45bf5c754633fb369b37f0400f152e79d1173bc49318087838`
- `SkimLingo-v0.2.0-beta.3.cdx.json` (CycloneDX SBOM): `c2b74e8040f07fbdaa162228c109bfee963aa4403336d6ca2b3b8bf252e98920`
- `SkimLingo-v0.2.0-beta.3-symbols.zip` (R8 `mapping.txt`): `3871d6ab2defac400228ca4160b57c5116ca848892beccd59fb418d728484acd`

### ၂) APK Signing Certificate စစ်ဆေးခြင်း
```bash
apksigner verify --print-certs --verbose SkimLingo-v0.2.0-beta.3-arm64-v8a-release.apk
```
`Verified using v3 scheme (APK Signature Scheme v3): true` ဖြစ်ကြောင်းနှင့် signer certificate SHA-256 digest မှာ အောက်ပါအတိုင်း ဖြစ်ကြောင်း အတည်ပြုပါ -
```text
4D:53:7F:5E:8B:F0:4F:7C:11:09:5A:1A:CA:67:29:65:43:8F:5C:68:65:D5:52:A3:7E:0A:E8:0F:77:68:9B:D7
```

---

## ၅။ ကိုယ်ရေးလုံခြုံမှု အကျဉ်းချုပ် (Privacy)

- **SkimLingo ကိုယ်ပိုင်ဆာဗာ၊ အကောင့်၊ analytics၊ ကြော်ငြာနှင့် မိုက်ခရိုဖုန်း (`RECORD_AUDIO`) ခွင့်ပြုချက် လုံးဝမရှိပါ။**
- **Local Mode -** GGUF မော်ဒယ် ထည့်သွင်းပြီးသည်နှင့် အင်တာနက်အသုံးပြုမှု လုံးဝမရှိဘဲ ဖုန်းပေါ်တွင်သာ လုပ်ဆောင်ပါသည်။
- **Cloud Mode (BYOK) -** သင်ကိုယ်တိုင် သတ်မှတ်ခွင့်ပြုထားသော provider ထံသို့သာ စာသားတိုက်ရိုက်ပေးပို့ပြီး သင်၏ API key သည် ဤစက်၏ Android Keystore ထဲတွင်သာ ရှိနေပါသည်။
- **သီးသန့်သိုလှောင်ခန်း -** စာတိုဘာသာပြန်ချက်များကို သိမ်းဆည်းမထားပါ။ စာအုပ်လုပ်ငန်းများ၊ translation cache၊ ဝေါဟာရစာရင်းများ၊ ကိုယ်ပိုင် skill များ၊ Cloud ဆက်တင်များ၊ hardware-backed API key များနှင့် ထည့်သွင်းထားသော မော်ဒယ်များကို အရန်ကူးယူခြင်း မပြုဘဲ (`allowBackup="false"`) အက်ပ်၏ သီးသန့်သိုလှောင်ခန်းထဲတွင်သာ သိမ်းဆည်းထားပြီး uninstall လုပ်သည့်အခါ အကုန်ဖျက်ပစ်ပါမည်။ အသေးစိတ်ကို [PRIVACY.md](PRIVACY.md) တွင် ဖတ်ရှုနိုင်ပါသည်။

---

## ၆။ လိုင်စင်များ (Licenses)

- **SkimLingo အက်ပ်နှင့် `voxnexus-mt.cpp` အင်ဂျင် -** [MIT License](LICENSE) (`Copyright (c) 2026 VoxNexus` နှင့် contributors များ)။
- **မော်ဒယ် weights (`VoxNexus-MT-0.6B` / `Q4_0 GGUF`) -** ဤ repository တွင် ထည့်သွင်းမထားပါ။ **VoxNexus MT Community License 1.0** (`Copyright (c) 2026 CYBERNEXUS TECHNOLOGY PTE. LTD.`) အောက်တွင် ထုတ်ဝေထားပြီး **T5Gemma 2** မှ ဆင်းသက်ထားသဖြင့် [Gemma Terms of Use](https://ai.google.dev/gemma/terms) နှင့် [Gemma Prohibited Use Policy](https://ai.google.dev/gemma/prohibited_use_policy) ကို လိုက်နာရပါမည်။
- **ဖောင့်များနှင့် ပြင်ပ libraries -** `Noto Serif CJK` (`song_serif.otf`) နှင့် EPUB export တွင် ထည့်သွင်းပေးသော `Noto Sans Myanmar` တို့သည် **SIL Open Font License 1.1** အောက်တွင် ရှိပြီး AndroidX / Jetpack Compose / Kotlin / ggml လိုင်စင်များကို [NOTICE](NOTICE) နှင့် `.cdx.json` SBOM တွင် ဖော်ပြထားပါသည်။
