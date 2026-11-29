<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/assets/full-logo-dark.png">
    <source media="(prefers-color-scheme: light)" srcset="docs/assets/full-logo-light.png">
    <img src="docs/assets/full-logo-dark.png" alt="Locian Logo" width="340">
  </picture>
</p>

<p align="center">
  <strong>100% On-Device, Offline LLM Android Application</strong><br>
  Powered by Jetpack Compose, Clean Architecture, and <code>llama.cpp</code> via Native NDK C++ JNI Bindings.
</p>

<p align="center">
  <a href="https://github.com/cipherAman/Locian/releases/latest"><img src="https://img.shields.io/github/v/release/cipherAman/Locian?style=for-the-badge&color=fa010e&label=Release" alt="Latest Release"></a>
  <a href="app/"><img src="https://img.shields.io/badge/Platform-Android_8.0%2B_(API_26%2B)-3DDC84?style=for-the-badge&logo=android&logoColor=white" alt="Android 8.0+"></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-Apache_2.0-blue?style=for-the-badge" alt="Apache 2.0 License"></a>
  <a href="LICENSE-MIT"><img src="https://img.shields.io/badge/Native_Engine-MIT-green?style=for-the-badge" alt="MIT License"></a>
  <a href="https://github.com/cipherAman/Locian/actions/workflows/codeql.yml"><img src="https://img.shields.io/github/actions/workflow/status/cipherAman/Locian/codeql.yml?branch=main&style=for-the-badge&label=CodeQL%20Security" alt="CodeQL Status"></a>
  <a href="https://cipheraman.github.io/Locian/"><img src="https://img.shields.io/badge/Website-Live_Showcase-0ea5e9?style=for-the-badge&logo=googlechrome&logoColor=white" alt="Live Website"></a>
</p>

<p align="center">
  <a href="https://cipheraman.github.io/Locian/"><strong>🌐 Live Website & Simulator</strong></a> •
  <a href="https://cipheraman.github.io/Locian/guide.html"><strong>📖 User Guide & Docs</strong></a> •
  <a href="https://github.com/cipherAman/Locian/releases/latest"><strong>📥 Download APK (v1.0.0)</strong></a> •
  <a href="#benchmarks"><strong>⚡ Benchmarks</strong></a> •
  <a href="#getting-started"><strong>🚀 Quickstart</strong></a>
</p>

---

## Overview

**Locian** is a privacy-first, 100% offline local language model (LLM) Android application. It runs quantized **GGUF** models directly on physical device silicon with zero network requests, zero background tracking, and zero subscription costs.

By coupling Google's modern **Jetpack Compose Material 3** stack with the bare-metal performance of **`llama.cpp`** through high-performance Android NDK JNI bindings, Locian delivers responsive streaming token generation across a wide range of devices—from budget 4 GB phones to 16 GB+ flagship hardware.

> **✅ True Open Source** — Locian is dual-licensed under **Apache 2.0** (Kotlin code) and **MIT** (native C++ inference engine). Both are OSI-approved licenses permitting private, academic, and commercial use.

---

## App Showcase

<table align="center">
  <tr>
    <td align="center" width="25%">
      <strong>Streaming Chat & Code</strong><br><br>
      <img src="docs/assets/screenshot-chat.png" alt="Locian Chat Screen" width="220"><br>
      <em>Real-time token streaming with syntax highlighting and telemetry pill</em>
    </td>
    <td align="center" width="25%">
      <strong>Welcome & Quick Prompts</strong><br><br>
      <img src="docs/assets/screenshot-empty.png" alt="Locian Empty State" width="220"><br>
      <em>Clean landing dock with one-tap prompt starter suggestions</em>
    </td>
    <td align="center" width="25%">
      <strong>Inference Tuning (Dark)</strong><br><br>
      <img src="docs/assets/screenshot-settings-dark.png" alt="Locian Dark Settings" width="220"><br>
      <em>Live parameter tuning (Temp, Top-P, Min-P, CPU Threads, Context)</em>
    </td>
    <td align="center" width="25%">
      <strong>High-Contrast Light Theme</strong><br><br>
      <img src="docs/assets/screenshot-settings-light.png" alt="Locian Light Settings" width="220"><br>
      <em>Edge-to-edge transparent system bars with high daylight readability</em>
    </td>
  </tr>
</table>

---

## Key Features

- 🔒 **100% Offline & Private:** Zero network requests, zero background tracking, zero remote APIs. Prompts, weights, and conversations never leave device flash storage.
- ⚡ **Dynamic Hardware Acceleration:** Startup CPU capability detection selects dedicated native binaries compiled for ARM NEON, ARMv8.2 FP16, Dot-Product, and ARMv8.4 i8mm instructions.
- 🛡️ **Adaptive Memory Guard:** Automated RAM profiling calibrates KV cache allocation and context limits to prevent Android Low-Memory Killer (LMK) process termination.
- 🧠 **Reasoning Model Support:** Native collapsible `<think>` block folding for reasoning models (DeepSeek R1, Qwen) with automatic token budget safeguards.
- 📊 **Real-Time Telemetry:** Post-generation telemetry pill displays Decode Speed (`tok/s`), Time to First Token (`TTFT in ms`), and total token output.
- 📦 **In-App Model Catalog:** Curated library of mobile-optimized GGUF models with byte-level HTTP Range resume support and SHA-256 verification.
- 📂 **Custom GGUF File Sideloading:** Load any `.gguf` file stored on internal storage or SD card via the system file picker.
- 💬 **Persistent SQLite History:** Clean Room database architecture with multi-conversation support, thread renaming, deletion, and search.
- 🎛️ **Granular Inference Tuning:** Real-time sliders for Temperature, Top-P, Min-P, Context Window size, CPU Thread allocation, system prompts, and memory mapping (`mmap`).

---

## <a name="benchmarks"></a>Physical Hardware Benchmarks

Real-world decode speeds measured running **Qwen 2.5 0.5B** and **Llama 3.2 1B** (`Q4_K_M`) on bare-metal Android devices:

| Chipset | Architecture Tier | Qwen 2.5 0.5B | Llama 3.2 1B | Qwen 2.5 1.5B |
|:---|:---|:---:|:---:|:---:|
| **Snapdragon 8 Gen 3 / 8 Elite** | Flagship (Cortex-X4 / Oryon) | **48.5 tok/s** | **31.2 tok/s** | **24.5 tok/s** |
| **MediaTek Dimensity 9300+** | All-Big-Core (Cortex-X4) | **44.0 tok/s** | **28.6 tok/s** | **21.8 tok/s** |
| **Google Tensor G4 (Pixel 9)** | ARMv9.2 FP16 / i8mm | **34.2 tok/s** | **22.0 tok/s** | **17.2 tok/s** |
| **Snapdragon 7+ Gen 2** | Midrange Performance Tier | **29.5 tok/s** | **19.4 tok/s** | **15.1 tok/s** |
| **MediaTek Helio G99** | Budget Testbed (Cortex-A76) | **18.4 tok/s** | **11.2 tok/s** | **8.5 tok/s** |

---

## Verified Mobile Model Matrix

All models in the built-in catalog are verified for mobile memory ceilings:

| Model | Parameters | Quantization | Size | Min RAM | Context | Recommended Workload |
|:---|:---:|:---:|:---:|:---:|:---:|:---|
| **Qwen 2.5 0.5B Instruct** | 0.49B | `Q4_K_M` | ~380 MB | 2 GB | 2048 | Ultra-fast extraction, classification, quick Q&amp;A |
| **Llama 3.2 1B Instruct** | 1.23B | `Q4_K_M` | ~770 MB | 3 GB | 2048 | Instruction following and general dialogue synthesis |
| **Qwen 2.5 1.5B Instruct** | 1.54B | `Q4_K_M` | ~940 MB | 4 GB | 4096 | Code generation, technical reasoning, multilingual |
| **DeepSeek R1 Distill Qwen 1.5B** | 1.54B | `Q4_K_M` | ~1.00 GB | 4 GB | 4096 | Step-by-step chain-of-thought logic and reasoning |
| **SmolLM2 1.7B Instruct** | 1.71B | `Q4_K_M` | ~1.02 GB | 4 GB | 4096 | Synthetic reasoning benchmark model |
| **Gemma 2 2B IT** | 2.60B | `Q4_K_M` | ~1.71 GB | 4 GB | 4096 | Google sliding-window attention for dialogue clarity |
| **Llama 3.2 3B Instruct** | 3.21B | `Q4_K_M` | ~1.95 GB | 6 GB | 8192 | Complex multi-turn reasoning and structured generation |
| **Gemma 4 E2B IT** | E2B | `Q4_K_M` | ~3.42 GB | 6 GB | 8192 | Google DeepMind next-generation dense reasoning |

---

## <a name="getting-started"></a>Getting Started

### Method A: Install Pre-Built APK (Recommended for Users)

1. Download the latest release from the **[GitHub Releases](https://github.com/cipherAman/Locian/releases/latest)** page.
2. Tap the downloaded `.apk` file on your device and follow the installation prompt.
3. Open Locian, navigate to **Models**, tap **Download** on `Qwen 2.5 0.5B`, and begin chatting.

### Method B: Install via ADB (Recommended for Developers)

Enable **USB Debugging** on your phone (**Settings → Developer Options → USB Debugging**) and run:

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

### Method C: Build from Source

#### Prerequisites

| Requirement | Specification |
|:---|:---|
| **Android Studio** | Ladybug (2024.2.1) or newer |
| **JDK** | 17 (Eclipse Temurin / OpenJDK recommended) |
| **Android NDK** | `r27.0.12077973` (exact version matches build configuration) |
| **CMake** | `3.22.1` |
| **Target Device** | Android 8.0+ (API level 26+), ARM64 architecture |

```bash
# 1. Clone repository with submodules (MANDATORY — llama.cpp & cpu_features)
git clone --recurse-submodules https://github.com/cipherAman/Locian.git
cd Locian

# 2. If already cloned without submodules, fetch them:
git submodule update --init --recursive

# 3. Create local.properties and point to your Android SDK
cp local.properties.example local.properties
# Edit local.properties: sdk.dir=/path/to/Android/Sdk

# 4. Assemble the release or debug APK
./gradlew assembleDebug

# 5. Install directly to connected device
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

> **⚠️ Submodules are required.** The native engine relies on `external/llama.cpp` and `external/cpu_features`. Building without `--recurse-submodules` will result in CMake configuration failure.

---

## Sideloading Custom GGUF Models

Locian allows importing any custom GGUF weights directly into the application:

1. Download your desired GGUF model from Hugging Face onto your computer.
2. Transfer the file to your device's `Download/` folder:
   ```bash
   adb push DeepSeek-R1-Distill-Qwen-1.5B-Q4_K_M.gguf /sdcard/Download/
   ```
3. Open Locian, go to the **Models** tab, and tap **Import Custom Model**.
4. Select the `.gguf` file using Android's system document picker.
5. Tap the imported model to activate it.

---

## Architecture Overview

Locian follows **Clean Architecture** with strict modular boundaries and unidirectional data flow:

```
Locian/
├── app/                          # Application entry point, Hilt DI graph, Top-level Navigation
├── core/
│   ├── core-model/               # Pure Kotlin data classes (ChatMessage, ModelInfo, InferenceConfig)
│   ├── core-common/              # AppResult, Formatters, Coroutine Dispatchers
│   └── core-ui/                  # Material 3 Theme, Typography, TelemetryPill, MarkdownBubble
├── inference/                    # Native C++ JNI bridge, llama.cpp, Dynamic CPU Dispatcher
├── data/
│   ├── data-database/            # Room SQLite DB, Message & Conversation DAOs
│   ├── data-datastore/           # Jetpack DataStore (Inference sampling parameters, active model)
│   ├── data-network/             # OkHttp streaming downloader with HTTP Range byte-level resume
│   └── data-repository/          # Repository implementations (Inference, Chat, Model)
├── domain/
│   └── domain-inference/         # Pure Use Cases (StreamChatResponse, LoadModel, ManageConversation)
└── feature/
    ├── feature-chat/             # Jetpack Compose Chat UI, streaming message bubble, input dock
    ├── feature-models/           # In-app catalog, download manager, custom GGUF file loader
    ├── feature-settings/         # Inference sliders, system prompt editor, theme toggle
    └── feature-conversations/    # Drawer conversation history, rename, delete
```

### Dynamic CPU Binary Dispatching

Locian dynamically links the optimal native binary matching your device's CPU instructions at runtime:

| Native Shared Object | Target Architecture | Silicon Instruction Sets |
|:---|:---|:---|
| `liblocian_inference_v8_4_fp16_dotprod_i8mm.so` | ARMv8.4-A+ | NEON + FP16 + DotProd + Int8 Matrix Multiply (`i8mm`) |
| `liblocian_inference_v8_4_fp16_dotprod.so` | ARMv8.4-A | NEON + FP16 + Dot-Product |
| `liblocian_inference_v8_2_fp16_dotprod.so` | ARMv8.2-A | NEON + Half-Precision FP16 + DotProd |
| `liblocian_inference_v8_2_fp16.so` | ARMv8.2-A | NEON + FP16 |
| `liblocian_inference_v8.so` | ARMv8-A Baseline | Universal 64-bit ARM NEON execution |
| `liblocian_inference.so` | x86_64 Emulator | Desktop development and emulator fallback |

---

## Inference Parameter Tuning

Configurable in real time via the **Settings** screen:

| Parameter | Valid Range | Default | Recommended | Description |
|:---|:---:|:---:|:---:|:---|
| **Temperature** | `0.0 – 2.0` | `0.70` | `0.2` (Code) / `0.7` (Chat) | Sampling randomness. `0.0` produces greedy/deterministic tokens. |
| **Top-P (Nucleus)** | `0.0 – 1.0` | `0.90` | `0.85 – 0.95` | Limits token candidates to the top cumulative probability $P$. |
| **Min-P** | `0.0 – 1.0` | `0.05` | `0.05` | Prunes tokens below `Min-P * top_token_probability`. Prevents rambling. |
| **CPU Threads** | `1 – Cores` | `Auto` | `Perf Cores - 1` | Compute threads allocated to `llama.cpp`. Avoids thermal throttling. |
| **Context Window** | `512 – 8192` | `2048` | `2048` (4GB) / `4096` (8GB+) | Active sequence memory. Larger contexts increase KV cache RAM usage. |
| **Memory Map (mmap)** | `Boolean` | `Enabled` | `Enabled` | Maps weights from storage into virtual memory, reducing heap usage. |

---

## Contributing

Contributions are welcome! Please review [CONTRIBUTING.md](CONTRIBUTING.md) for branch strategy and coding guidelines.

- 🐛 [Report a Bug](.github/ISSUE_TEMPLATE/bug_report.yml)
- 💡 [Request a Feature](.github/ISSUE_TEMPLATE/feature_request.yml)
- 📦 [Request a Model](.github/ISSUE_TEMPLATE/model_request.yml)
- 🔀 Submit a Pull Request

---

## Security

Locian takes privacy and security seriously. If you discover a vulnerability, please report it privately via **[GitHub Private Vulnerability Reporting](https://github.com/cipherAman/Locian/security/advisories/new)** instead of opening a public issue. See [SECURITY.md](SECURITY.md) for details.

---

## Acknowledgements

- [**llama.cpp**](https://github.com/ggerganov/llama.cpp) by Georgi Gerganov and the open-source community — the high-performance C++ LLM inference engine powering Locian (MIT License).
- [**google/cpu_features**](https://github.com/google/cpu_features) — hardware capability detection library (Apache 2.0).
- The Android, Jetpack Compose, and Kotlin teams at Google.

---

## License

Locian is dual-licensed under open-source licenses:

| Layer | License |
|:---|:---|
| **Android Application & Kotlin Modules** (`app/`, `core/`, `data/`, `domain/`, `feature/`) | [Apache 2.0](LICENSE) |
| **Native C++ JNI Inference Bridge** (`inference/src/main/cpp/`) | [MIT](LICENSE-MIT) |
| **llama.cpp** (`external/llama.cpp/`) | [MIT](https://github.com/ggerganov/llama.cpp/blob/master/LICENSE) |
| **google/cpu_features** (`external/cpu_features/`) | [Apache 2.0](https://github.com/google/cpu_features/blob/main/LICENSE) |

© 2026 Locian Contributors. Built with ❤️ for on-device privacy.
