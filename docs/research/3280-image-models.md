# Image generation and editing for Jandal

Research for #3280. Nothing here is decided.

Desk research, 27 Dec 2026. Nothing was run. Web pages were read on 26–27 Dec 2026 unless another date is given. **M** = measured by the named person. **C** = claim by the maker. **D** = my arithmetic.

## Short answer

Yes on some phones, but not as a general feature yet. A Galaxy S26 makes a 256×256 image in 23.5 s. On the Galaxy S23 Ultra, older Stable Diffusion 1.5 should take seconds. Newer models that edit from an instruction ("make the apple green") have crashed there. A test build made FLUX.2 klein images in about 25 s on another phone with the same chip, but with 16 GB of memory. A fix shipped on 24 December, and I found no public report of it working on an S23 Ultra. The S21 has no working fast route that I found.

Do three things, in this order:

1. Add background removal on the phone. It is small and needs no image model from us.
2. Connect to the user's own computer for generation and editing. `stable-diffusion.cpp` supports all three models the owner runs. This needs an owner decision, because our rules say all inference runs on the phone.
3. Test on-phone generation on our two phones before promising it.

## 1. On the phone

### MediaPipe Image Generator: do not build on it

- The [codelab](https://codelabs.developers.google.com/mp-image-generation-basic-android#0) is still up, with no warning.
- Google removed the sample on 4 Feb 2026 with the message ["Remove no longer supported Image Generation samples"](https://github.com/google-ai-edge/mediapipe-samples/commit/643457b51).
- The guide's address now redirects to a [general page](https://developers.google.com/edge/mediapipe/solutions) that does not list image generation.
- The last library release was [0.10.26.1, 15 Jul 2025](https://dl.google.com/dl/android/maven2/com/google/mediapipe/tasks-vision-image-generator/maven-metadata.xml).
- It takes only models that exactly match Stable Diffusion (SD) 1.5. Google claimed ["~15 seconds"](https://developers.googleblog.com/en/mediapipe-on-device-text-to-image-generation-solution-now-available-for-android-developers/) on high-end phones (C, 2023).

I found no formal deprecation notice.

### Speeds and sizes

| Model and route | Does | Files | Peak memory | Time and size | Phone, source, date |
|---|---|---|---|---|---|
| Bonsai Image 4B, LiteRT, CPU | Generate | 4.26 GB | 4.6 GiB | 23.5 s, 256² | Galaxy S26, M by the [sample app](https://huggingface.co/litert-community/Bonsai-Image-ternary-4B/blob/main/android/README.md), 9 Oct 2026 |
| Same | Generate | 4.26 GB | 5.0 GiB | 66.2 s, 512² | Same, 28 Sep 2026 |
| Same, 2 steps (others use 4) | Generate | 4.26 GB | not given | 103 s, 256²; 200 s, 512² | Galaxy S22 Ultra, M by an [app developer](https://huggingface.co/litert-community/Bonsai-Image-ternary-4B#measured-in-an-app-on-three-galaxy-phones), undated |
| FLUX.2 klein 4B, LiteRT, GPU | Generate and edit | 6.2 GB | largest part 912 MB; total not given | 306 s generate, 328–369 s edit, 256² | Pixel 8a, M by the [converter](https://github.com/google-ai-edge/LiteRT-LM/blob/main/omni/docs/FLUX.2-klein-4B-LiteRT.README.md), undated |
| FLUX.2 klein 4B, Local Dream, NPU | Generate and edit | not checked | not given | 30.2 s, size not stated | Snapdragon 8 Elite class (Hexagon v79), M by the [contributor who wrote the speed-up](https://github.com/xororz/local-dream/pull/365), 22 Nov 2026 |
| FLUX.2 klein 4B, Local Dream test build, NPU | Generate (edit not tested) | not checked | not given | 24.5–25.0 s, 512²; crashed at 1024² | iQOO 11S, 8 Gen 2, 16 GB, M by a [user](https://github.com/xororz/local-dream/issues/366), 11 Dec 2026 |
| FLUX 3 Image Klein, Local Dream, NPU (8 Elite class) | Generate and edit | [9.0 GB](https://github.com/xororz/local-dream/releases) | not given | 93.3 s | Snapdragon 8 Elite class, same contributor, 22 Nov 2026 |
| Qwen Image 2.1 Turbo, same | Generate and edit | about 7 GB for the main part | not given | 86.0 s | Same |
| SDXL (Animagine 3.1), NPU | Generate, inpaint | [3.4–3.8 GB](https://huggingface.co/xororz/sdxl-qnn/tree/main) for similar packs | not given | 55 s, 1024² | POCO F7, 8s Gen 4, 12 GB, M by a [user](https://github.com/xororz/local-dream/pull/388), 23 Dec 2026 |
| SD 1.5, Qualcomm NPU | Generate, inpaint | [about 1.05 GB](https://huggingface.co/xororz/sd-qnn/tree/main) | not given | 8–15 s, 512², 20 steps | 8 Gen 2, C by the [Off Grid app](https://dev.to/alichherawalla/how-to-run-stable-diffusion-on-your-android-phone-on-device-ai-image-generation-2gbe), Dec 2026 |
| SD 1.5, model time only | Generate | as above | see source | about 4.5 s (D: 40 × 108 ms + 0.2 s) | 8 Gen 2 equivalent, M by [Qualcomm](https://huggingface.co/qualcomm/Stable-Diffusion-v1.5), 18 Dec 2026 |
| DreamLite2 | Generate and edit | not released | 1.4 GiB | 2.1 s generate, 6.9 s edit, 1024² | Xiaomi 15 Pro, M by the [authors](https://arxiv.org/abs/2612.12225), 8 Dec 2026 |
| BlazeEdit | Remove objects, extend, relight; no text prompt | no weights found | not given | 0.29 s | Pixel 10, M by the [authors](https://arxiv.org/abs/2605.28067), May 2026 |

The first DreamLite claims [under 1 s](https://arxiv.org/abs/2603.28713) on a Xiaomi 14, but with prompts encoded in advance.

**The S23 Ultra problem.** Two S23 Ultra owners reported the new models failing in Local Dream ([25 Nov](https://github.com/xororz/local-dream/issues/366), [20 Dec](https://github.com/xororz/local-dream/issues/381)). SD 1.5 worked for one. On an iQOO 11S with the same chip and 16 GB, a test build made correct FLUX.2 klein images at 512² in about 25 s, but crashed at 1024². [Version alpha.10](https://github.com/xororz/local-dream/releases/tag/v3.0.0-alpha.10) (24 Dec) says it fixes 8 Gen 2 crashes and black images. The contributor who wrote the fix says the final code was [not run on a device](https://github.com/xororz/local-dream/pull/390).

### Runtimes

| Route | State |
|---|---|
| LiteRT / LiteRT-LM | Closest to our stack. Has an [experimental text-to-image runner](https://github.com/google-ai-edge/LiteRT-LM/tree/main/omni) in C++. I saw no Kotlin API. On the S26, Bonsai ran only on the CPU |
| stable-diffusion.cpp | Widest [model list](https://github.com/leejet/stable-diffusion.cpp). Has Vulkan and OpenCL; I found no reliable phone GPU timings. Local Dream uses a [fork](https://github.com/happyyzy/stable-diffusion.cpp) for the Snapdragon NPU |
| MNN | Local Dream's CPU/GPU fallback for SD 1.5: [about 2 GB of free memory](https://ld-guide.chino.icu/compatibility), up to 512². GPU output is broken on [some MediaTek phones](https://ld-guide.chino.icu/known-issues) |
| ONNX Runtime | ImageToolbox offers SD 1.5 (about 850 MB) and larger editors. Its [timings](https://huggingface.co/T8RIN/imagetoolbox-diffusion-models) (94–393 s) come from an emulator on a Mac, not a phone |
| ExecuTorch | Has a [Qualcomm example](https://github.com/pytorch/executorch/tree/main/examples/qualcomm/qaihub_scripts/stable_diffusion) for SD 2.1. No timing found |
| Qualcomm AI Hub / QNN | Best measured route for SD 1.5. One build per chip family |
| Samsung NPU | No route found for the Exynos 2100. Local Dream's [Exynos request](https://github.com/xororz/local-dream/issues/318) is still open |
| MediaTek NPU | LiteRT supports [Dimensity 7300, 8300, 9000, 9200, 9300, 9400 and 9500](https://developers.google.com/edge/litert/next/mediatek). No phone image timing found |
| ML Kit GenAI / Gemini Nano | Reads images only. The [feature list](https://developers.google.com/ml-kit/genai) has no image generation or editing |

Local Dream's code is [CC BY-NC 4.0](https://github.com/xororz/local-dream/blob/master/LICENSE), so do not copy it into our Apache-2.0 source.

### Jobs that need no diffusion model

| Job | Option | Size | Speed |
|---|---|---|---|
| Cut out the subject | [ML Kit Subject Segmentation](https://developers.google.com/ml-kit/vision/subject-segmentation) (beta, no service promise) | [about 200 KB](https://developers.google.com/ml-kit/vision/subject-segmentation/android) in the app; model comes through Play services | about 200 ms, Pixel 7 Pro, C |
| Cut out people | [MODNet](https://huggingface.co/litert-community/MODNet-LiteRT), LiteRT | 26 MB | 18 ms GPU, Galaxy S26, M |
| Cut out objects | [DIS / IS-Net](https://huggingface.co/litert-community/DIS-ISNet-LiteRT), LiteRT | 176 MB | 72 ms GPU, Galaxy S26, M |
| Erase an object under a mask | [LaMa](https://huggingface.co/qualcomm/LaMa-Dilated) | 174 MB; this version was trained on faces | 76 ms, 512², 8 Gen 2 equivalent NPU, M by Qualcomm |
| Upscale 4× | [Real-ESRGAN x4v3](https://huggingface.co/qualcomm/Real-ESRGAN-General-x4v3) | 1.3–4.7 MB | 1.7–5.9 ms per 128² tile, same chip, M by Qualcomm |

## 2. Smallest useful version per phone

| Tier | Offer | Do not offer yet |
|---|---|---|
| 12 GB Snapdragon flagship (S23 Ultra) | Cut-out, erase, upscale. Then an opt-in trial of SD 1.5 at 512² (about 1.05 GB) | Instruction edits, until section 6 passes |
| 8 GB (S21) | Cut-out; upscale once measured | Generation. Bonsai's authors call 8 GB "the floor", and its peak is 4.6 GiB |
| Mid-range (7s Gen 3) | Cut-out | Generation. Local Dream covers [Hexagon V68 or newer](https://ld-guide.chino.icu/compatibility), but I found no 7s Gen 3 timing |

Rules for any on-phone generation:

- **Unload the chat model first**, through the existing `initializationMutex` path. Reload it afterwards, and show that chat is paused.
- **Load one part at a time** (text encoder, main model, decoder).
- **Check free memory and heat first.** The S26 slowed after about 20 s.
- **Measure anonymous memory.** From 15 Feb 2027, Play's foreground limits are 2.25 GB on 8 GB phones and 3.25 GB on 12 GB phones (#2674). Bonsai's peaks also count file-backed memory, so they do not compare directly.

## 3. On the user's own computer

### Servers

| Server | Fit | Progress / cancel | Login | TLS |
|---|---|---|---|---|
| **stable-diffusion.cpp `sd-server`** | [Lists](https://github.com/leejet/stable-diffusion.cpp) Qwen Image 2.1, [its Turbo version](https://github.com/leejet/stable-diffusion.cpp/blob/master/docs/models/qwen_image_2.1.md), FIBO 2 Edit Turbo and FLUX 3 Klein. Vulkan suits AMD | [Job API](https://github.com/leejet/stable-diffusion.cpp/blob/master/examples/server/api.md) with steps, previews and cancel | [API key](https://github.com/leejet/stable-diffusion.cpp/blob/master/examples/server/README.md) | No option documented |
| ComfyUI | Flexible, but each model needs its own workflow file | [WebSocket progress, `/interrupt`](https://docs.comfy.org/development/comfyui-server/comms_routes) | No option in its [start-up flags](https://github.com/comfyanonymous/ComfyUI/blob/master/comfy/cli_args.py) | Yes, certificate flags |
| InvokeAI | [Lists](https://github.com/invoke-ai/InvokeAI) FLUX.3, Qwen Image 2.1 and AMD on Linux. I did not see FIBO | Not checked | [Tokens in multi-user mode](https://invoke.ai/features/multi-user-mode/api-guide/) | Not checked |
| SwarmUI | Its [own API](https://github.com/mcmonkeyprojects/SwarmUI/blob/master/docs/API.md) | WebSocket progress and previews | Optional token | Not checked |
| MCP | A way to call tools, not an image server; belongs with #944 | Varies | Varies | Varies |

**OpenAI-style image endpoint** (`/v1/images/generations` and `/v1/images/edits`): `sd-server` and AMD-backed [Lemonade](https://github.com/lemonade-sdk/lemonade/blob/main/docs/api/openai.md) offer both. [LocalAI](https://localai.io/docs/models/capabilities/vision/image-generation/) documents both too. Ollama's [compatibility page](https://github.com/ollama/ollama/blob/main/docs/api/openai-compatibility.mdx) lists no image endpoint. The plain format has no step progress or cancel.

**Choice:** start with `sd-server`'s job API. Add the OpenAI format second, for other servers.

### Connection

- **Finding and pairing.** Show a QR code on the computer holding the address, a key and the certificate fingerprint. Allow typing them too. I found no network discovery in `sd-server`, so automatic finding needs a helper.
- **Encryption.** Our release build blocks plain HTTP, and a build check enforces it (`app/build.gradle.kts`, #1678). Keep that: Android's [exceptions](https://developer.android.com/privacy-and-security/security-config) are fixed by domain, so they do not suit an address the user types.
  - *Home network:* a small HTTPS proxy in front of the server, with its certificate pinned at pairing. The app trusts only system certificates today, so this connection needs its own certificate check in code.
  - *Away from home:* [Tailscale Serve](https://tailscale.com/kb/1312/serve) gives the machine a certificate on its private name. Never suggest opening a router port.
- **Android permission.** We target SDK 36, so local access still works. From target 37, Android [blocks it by default](https://developer.android.com/privacy-and-security/local-network-permission). The app must ask for `ACCESS_LOCAL_NETWORK` or use the system picker. Google's [definition](https://developer.android.com/privacy-and-security/local-network-definition) excludes VPN connections, but also lists the 100.64.0.0/10 range that Tailscale uses. Test this.
- **Computer asleep.** The phone sees a timeout. A refused permission usually looks the same, so check that first. Then say "Can't reach your computer. It may be asleep", with Retry.
- **Lost connection.** Ask again by job number. `sd-server` keeps finished jobs for 600 s.
- **Privacy.** Say at pairing that photos leave the phone.

### Text models and the "no cloud LLM" rule

The same connection could serve text: [llama.cpp's server](https://github.com/ggml-org/llama.cpp/blob/master/tools/server/README.md) has API keys and optional TLS.

A computer the user owns is not a cloud, but [ADR-0003](../adr/0003-local-first-no-cloud-inference.md) says language and speech models run on the phone. It does not mention images or a user's own computer, so the owner must decide. It also says gaps are to be solved with on-device models, and that any feature needing a new host must be named in `PRIVACY.md` and the Play Data safety form. The amendment must cover both. Suggested wording: *off by default; only a machine the user has paired; never a fallback; no cloud addresses offered; always labelled.* Accept only private or tailnet addresses, or the box could reach a cloud service. Decide on text separately: it would send chat history and memories, not one picture.

## 4. Licences

My reading, not legal advice. Jandal is non-commercial (ADR-0017).

| Model | Licence | Offer as a download in a free app? | User runs it at home? | Outputs |
|---|---|---|---|---|
| Qwen Image 2.1 Turbo | [Qwen Research](https://huggingface.co/Qwen/Qwen-Image-2.1-Turbo/blob/main/LICENSE) | Risky: "research or evaluation purposes only" | Same limit, even at home | No separate grant for general use |
| FIBO 2 Edit Turbo | [CC BY-NC 4.0](https://huggingface.co/briaai/Fibo-2.0-edit-turbo) | Non-commercial sharing with credit; the source is gated | Yes, non-commercial | Card says commercial use needs an agreement |
| FLUX 3 Image Klein | [FLUX Kommunity 1.0](https://huggingface.co/black-forest-labs/flux-3-image-klein/blob/main/LICENSE.md) (gated; read from a [copy](https://huggingface.co/T8RIN/imagetoolbox-diffusion-models/blob/main/licences/flux-3/LICENSE.md)) | Ask first: use that "has impact on end users" is not non-commercial | Yes | BFL claims no ownership |
| FLUX.2 klein 4B, Bonsai Image 4B | Apache-2.0 ([FLUX.2](https://huggingface.co/black-forest-labs/FLUX.2-klein-4B), [Bonsai](https://huggingface.co/litert-community/Bonsai-Image-ternary-4B)) | Yes | Yes | No limit found |
| SD 1.5 | [OpenRAIL-M](https://huggingface.co/spaces/CompVis/stable-diffusion-license) | Yes, passing on its use rules | Yes | No rights claimed; use rules apply |
| DreamLite | [CC BY-NC 4.0](https://huggingface.co/carlofkl/DreamLite-mobile) | Non-commercial, with credit | Yes | Not stated |
| MODNet, IS-Net, LaMa | Apache-2.0 (cards above) | Yes | Yes | No limit found |
| Real-ESRGAN | BSD-3-Clause (card above) | Yes | Yes | No limit found |

I did not check Animagine or other community SD models. Bria's [RMBG 3.0](https://huggingface.co/briaai/RMBG-3.0) cut-out model is non-commercial.

For the first three, users should install the weights themselves. Jandal should not host or bundle them.

## 5. Policy and safety

**Google Play.** The [AI content policy](https://support.google.com/googleplay/android-developer/answer/13985936) requires in-app reporting and requires us to prevent banned content. It [covers](https://support.google.com/googleplay/android-developer/answer/14094294) text-to-image and image-to-image apps. I found no exception for on-device or own-computer models. In [August 2026](https://android-developers.googleblog.com/2026/08/ensuring-safety-genai-preventing-non-consensual-intimate-content.html) Google singled out "nudify" prompts, asked for test evidence, and warned against relying only on the model's filters.

| Check | On the phone | Own computer |
|---|---|---|
| Block sexual, child-abuse and "undress" prompts | Yes | Yes, before sending |
| Check the input photo | Yes, for edits | Yes, on the phone |
| Check the result before showing it | Yes, on the phone | Yes, on the phone; do not trust the server |
| Report button (chat already has one to extend) | Yes | Yes; no picture sent unless the user agrees |

**Marking.** Add a visible "Made with AI" label in the app and a signed C2PA record in the file. The [C2PA Android library](https://github.com/contentauth/c2pa-android) is Apache-2.0. Its record can be stripped, and a key inside an app can be extracted. [TrustMark](https://github.com/adobe/trustmark) is an MIT invisible watermark. SynthID for images is [limited to partners](https://arxiv.org/abs/2510.09263). Keep any mark the server added.

EU marking duties for makers of image systems have [applied since 2 Aug 2026](https://www.goodwinlaw.com/en/insights/publications/2026/08/alerts-technology-dpc-eu-ai-act-transparency-obligations-now-in-force); systems already on the market had until 2 Dec 2026. Whether Jandal counts needs legal advice.

## 6. Recommendation

| Option | Size | View |
|---|---|---|
| A. Background removal on the phone | S | Do first |
| B. Erase and upscale on the phone | M | After A, if people use it |
| C. Pair with the user's computer; images only | L | Best route to real editing. Needs the ADR |
| D. SD 1.5 on Snapdragon flagships | L | Trial only: one chip brand, older quality |
| E. Instruction edits on the phone | L | Wait for the S23 Ultra test below. If it fails, check again in about 3 months |

**First cheap experiment (no Jandal code).** Close Jandal first. Record time, anonymous memory plus swap, heat, and what Android closes.

1. S23 Ultra and S21: the Bonsai sample app at 256², three runs each.
2. S23 Ultra: Local Dream alpha.10 with SD 1.5, then FLUX.2 klein 4B at 512² for one generation and one edit.
3. Both: ML Kit cut-out on 20 ordinary photos, using a tiny test app.
4. Desktop: one edit per model through `sd-server`, including cancel and sleep.

**What would change the advice**

- FLUX.2 klein edits on the S23 Ultra in under 45 s, three times running, within the memory limit: move E ahead of C.
- Bonsai finishes on the S21 in under 60 s without Android closing it: add an 8 GB tier.
- SD 1.5 takes over 20 s or looks poor: drop D.
- DreamLite2 weights appear under a usable licence: test them.
- The owner keeps ADR-0003 as written: drop C.

The time limits are my suggestions.

**Follow-up issues**

1. **spike: time image models on the S23 Ultra and S21.** Run the experiment above.
   Report time, anonymous memory, heat and failures.
2. **feat: remove the background from a photo in chat.** Use ML Kit and save a transparent PNG. Handle the model download and missing Play services.
3. **decision: ADR for using a model on the user's own computer.** Amend ADR-0003 for images, using section 3's wording. Decide on text models separately.
4. **spike: pair the phone with `sd-server` over HTTPS.** QR pairing, pinned certificate, progress, cancel and asleep errors. Test home Wi-Fi and Tailscale, on target SDK 36 and 37.
5. **feat: safety base for generated images.** Prompt and result checks, report button, AI label and C2PA record. Finish before any generation feature ships.

## What I could not confirm

- Any successful FLUX.2 klein, FLUX 3 or Qwen Image run on an S23 Ultra itself.
- Any image timing on the Exynos 2100 or Snapdragon 7s Gen 3.
- Peak memory for the Local Dream models, and anonymous memory for any model.
- Speed of the owner's three models on an RX 9070 XT.
- Image size used in Local Dream's 8 Elite timings, and which chip the S22 Ultra had.
- The licence files in the gated FLUX 3 and Bria repositories. I read a copy for FLUX and the public card for Bria.
- How Play treats images made on a user's own computer.
- Whether Tailscale traffic needs the local-network permission on Android 17.
