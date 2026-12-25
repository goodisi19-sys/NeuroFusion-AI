# Журнал разработки
## 0.1-diagnostic — исходники
- Android arm64-v8a, русский диагностический экран, экспорт JSON; нет разрешения INTERNET.
- CPU: целочисленная операция и проверяемая сумма. GPU: GLES 3.1 pbuffer/SSBO, результат каждого элемента проверяется после синхронизации, renderer записывается (может быть software).
- NNAPI: перечисление драйверов, операция ADD на одном явно выбранном ACCELERATOR через createForDevices, проверка 256 результатов; системный fallback не допускается, внутренний путь vendor неизвестен. NNAPI deprecated API 35. Это не доказательство физического NPU.
- Отчёт включает SoC, ABI, SDK, память, thermal до/после; это не LLM-бенчмарк и не сопоставимый CPU/GPU/NPU throughput.
- Следующий этап: QNN/GenieX, проверка лицензий и подготовки моделей SM8750/SM8850, аппаратное профилирование; далее llama.cpp CPU/OpenCL/Vulkan и качество модели.
- CI, установка, фактическое выполнение на телефоне и SHA APK подтверждаются отдельно, после сборки.

## Проверенные upstream-кандидаты (2026-12-25)
- [GenieX](https://github.com/qualcomm/GenieX) BSD-3, Qualcomm SDK SM8750/SM8850; QAIRT имеет отдельные условия. Не включать проприетарный runtime без проверки лицензии.
- [llama.cpp Snapdragon](https://github.com/ggml-org/llama.cpp/blob/master/docs/backend/snapdragon/README.md) MIT, CPU/GPU/NPU бэкенды; тестировать фактически.
- [LiteRT-LM](https://github.com/google-ai-edge/LiteRT-LM) Apache-2; [Qualcomm samples](https://github.com/google-ai-edge/litert-samples/tree/main/samples/litert/qualcomm), SM8750.
- [MLC-LLM](https://github.com/mlc-ai/mlc-llm) Apache-2, Android GPU; [PocketOrca](https://github.com/PocketOrca/PocketOrca-LLM/blob/master/docs/RELEASE-NOTES-v1.4.3.en.md) MIT, MoE ускорение заявлено автором, не проверено здесь.
- [HybridInference](https://github.com/HarvardMadSys/hybridInference) серверный проект; [LocalFirst](https://github.com/MasteraSnackin/LFO) hackathon prototype; AgentFlow неоднозначное название, не проверенный мобильный backend.
- OpenRouter — только явные free IDs и нулевая цена, без платного fallback; Gemini/Groq — проверять фактический free-tier аккаунта, fail closed. Ни один облачный адаптер пока не подключён.

## CI run #1
Setup succeeded, Android packages installation failed. Job log endpoint returned BlobNotFound, so cause unconfirmed. Updated package installation: absolute SDK manager path, explicit license acceptance, sdk_root. Added window insets and compatible text share. Re-run required.

## CI run #2
Android SDK setup and Java compile succeeded; CPU unit test task completed. Native compilation failed: NNAPI header belongs under android/NeuralNetworks.h, fixed include. APK not yet delivered.
