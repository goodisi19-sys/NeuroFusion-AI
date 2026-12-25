# NeuroFusion benchmark v1 — воспроизводимый офлайн-тест

Цель: отделить ускорение исполнения конкретной модели от качества новой модели. Это тестовый набор, **не результаты на iQOO**. Файл sample.jsonl — искусственный пример, всегда `synthetic:true` и не может пройти итоговую проверку. Не передавайте эталонные ответы модели.

## Кандидаты, которые реально существуют

| Model ID и файл | Формат, размер весов | Назначение |
|---|---|---|
| [unsloth/Qwen3.5-2B-GGUF](https://huggingface.co/unsloth/Qwen3.5-2B-GGUF/tree/main), Qwen3.5-2B-Q4_0.gguf ([оригинальная карточка](https://huggingface.co/Qwen/Qwen3.5-2B)) | Q4_0, 1.21 GB | Начальный CPU/GPU/NPU candidate. Документированный пример GenieX |
| [unsloth/Qwen3-4B-GGUF](https://huggingface.co/unsloth/Qwen3-4B-GGUF/tree/main), Qwen3-4B-Q4_0.gguf ([оригинал](https://huggingface.co/Qwen/Qwen3-4B)) | Q4_0, 2.38 GB | Основной выбор для сравнения одного и того же файла на трёх backend |
| [google/gemma-4-E2B-it-qat-q4_0-gguf](https://huggingface.co/google/gemma-4-E2B-it-qat-q4_0-gguf/tree/main), gemma-4-E2B_q4_0-it.gguf | QAT Q4_0, 3.35 GB | Независимая архитектура; text-only, без mmproj |
| [Qwen/Qwen3-8B-GGUF](https://huggingface.co/Qwen/Qwen3-8B-GGUF/tree/main), Qwen3-8B-Q4_K_M.gguf | Q4_K_M, 5.03 GB | Экспериментальная планка качества CPU/GPU, NPU не гарантирован |

Карточки всех четырёх моделей указывают Apache-2.0; соблюдайте также лицензии SDK и NOTICE. Зафиксируйте revision SHA репозитория модели и SHA-256 конкретного файла после загрузки. Установщик не должен автоматически скачивать гигабайты без согласия пользователя.

Дополнительный NPU-вариант: [qualcomm/Qwen3-4B](https://huggingface.co/qualcomm/Qwen3-4B) предоставляет pre-exported GenieX QAIRT w4a16 для Snapdragon 8 Elite For Galaxy (QAIRT 2.51); [AI Hub model](https://aihub.qualcomm.com/mobile/models/qwen3_4b), идентификатор `ai-hub-models/Qwen3-4B`. Проверить совместимость SM8750 пользователя и наличие корректного bundle, не путать Galaxy SKU с iQOO. Qualcomm приводит примеры скорости декодирования этого runtime на другом устройстве; не считать их измерениями этого проекта. W4A16 и GGUF Q4_0 — отличающиеся конфигурации, не строго парный benchmark.

[GenieX Android installation](https://github.com/qualcomm/GenieX/blob/main/docs/en/run/android/install.mdx), [Android API](https://github.com/qualcomm/GenieX/blob/main/docs/en/run/android/api-reference.mdx), [llama.cpp Snapdragon](https://github.com/ggml-org/llama.cpp/blob/master/docs/backend/snapdragon/README.md), [Adreno/OpenCL](https://github.com/ggml-org/llama.cpp/blob/master/docs/backend/OPENCL.md), [NNAPI](https://developer.android.com/ndk/guides/neuralnetworks/), [QAIRT notices](https://github.com/qualcomm/geniex-qairt-plugin/blob/main/THIRD_PARTY_NOTICES.md).

## Подготовка телефона

- SM8750/Android ARM64 подтверждаются на реальном iQOO, а не идентификатором из рекламы. Сначала диагностический GPU/NPU test. NNAPI deprecated API 35; явный createForDevices без системного CPU fallback подтверждает выбранный драйвер, но не гарантирует, что каждая операция аппаратно выполнена на NPU. GenieX CPU/GPU/NPU alias и фактический offload записывать раздельно.
- Сохранить build/SDK commit, SoC, ОС, plugin версии, model SHA, tokenizer/chat template, sampling, seed, output cap, контекст, threads/offload, стартовую температуру и заряд. Сравнивать один файл, одну конфигурацию и один телефон; backend является единственным экспериментальным различием. Не выдавать разные кванты за парные.
- Одна модель загружена одновременно; сначала 2B, затем 4B, Gemma, только затем 8B. Память не равна размеру файла: KV cache, runtime buffers, NPU mappings и ОС расходуют RAM. Стартовый контекст 2048, затем 4096. Предложенные пороги PSS <=6656 MiB, свободная/доступная память >1536 MiB. При lowMemory/LMK/thermal severe прекратить; не включать замедленные/ошибочные fallback как NPU.
- Свободное место ~12–13 GB для одной крупной модели (из-за временного файла загрузки и runtime cache); ~20 GB при хранении всех, больше при наличии QAIRT bundle. Это ориентиры, проверьте реальный объём перед загрузкой.
- Offline tests: режим полёта, фиксированная яркость, заряд 40–80%, unplugged, сопоставимая стартовая температура; не отключать штатное тепловое ограничение. На каждой конфигурации 1 cold load, 1 warmup, затем 5 повторов каждого теста, чередовать backend по блокам и охлаждать устройство до сопоставимого исходного уровня.

## Полученный диагностический отчёт телефона (не LLM benchmark)

Пользователь подтвердил запуск диагностической Android-сборки на V2463A: API 37, SM8750 QTI, 8 CPU cores, Adreno 830. RAM total 11 661 385 728 B (~10.86 GiB), available до теста 3 619 397 632 B (~3.37 GiB), thermal status 0. CPU проверка корректности прошла (18 265 625 ns за 20 runs x 1 048 576 элементов). GPU compute проверка корректности на Adreno 830 прошла (1 855 833 ns, 65 536 элементов). Нагрузки различны — **нельзя вычислять отношение ускорения CPU/GPU по этим цифрам**. NNAPI показал только reference driver, type 2 (CPU), отдельный accelerator не обнаружен; это не доказывает отсутствие аппаратного Hexagon NPU или невозможность GenieX/QAIRT. Физический телефон подтвердил CPU/GPU compute, но пока не LLM inference на них.

Реальное доступное окно ~3.37 GiB в момент измерения ограничивает следующий запуск. Сначала Qwen3.5-2B Q4_0 (1.21 GB), 2048 context или меньше; ориентировочное admission условие перед загрузкой: текущая available RAM > размер файла в MiB + 1536 MiB резерва + 512 MiB runtime headroom. Это эвристика, не гарантия фактического PSS. Не запускать 4B, Gemma или 8B, пока новая проверка памяти и 2B benchmark не подтвердят запас. Android может освобождать cache и изменить available, проверять динамически во время нагрузки и прекращать при lowMemory; не считать 12 GB паспортной RAM свободной памятью.

## Запуск

В benchmark/cases.json 36 уникальных заданий: 12 русский (извлечение, строгий JSON, выполнение инструкций), 12 логика/арифметика, 12 код (рассуждение о функции и её тест-векторах). Передавать модели **только prompt**. Ответы должны быть JSON; Markdown, лишние ключи, дублирующиеся ключи, неверные типы и невалидные числа не принимаются. Типы проверяются строго (true != 1; целое != float). Оценка кода — прогноз ожидаемого результата, **не исполнение сгенерированного кода и не доказательство способности генерировать программы**. Дополнительный code-gen benchmark потребует отдельного sandbox и безопасности; evaluator ничего не исполняет из ответа.

Для качества сначала no-thinking/reasoning disabled где поддержано, лимит 256 generated tokens; на отдельном сложном наборе 768–1024 tokens с разрешённым thinking, без смешивания. Если модель не может отключить thinking, фиксировать это отдельно. В answer сохраняется только финальный пользовательский ответ с документированным штатным отделением reasoning; не очищать Markdown post-hoc. Сравнение качества использует repeat=1, остальные повторения используются для скоростных измерений и проверки ошибок. Отдельно выполнить синтетические performance prompts (128/1024/3072 входных токенов, 128 выходных), фиксировать время prefill и TTFT, decode и end-to-end. Benchmark v1 оценивает реальные задачи; эксперимент с фиксированным числом токенов и cold load отдельно.

Пример (Python 3.10+ без пакетов, из корня репозитория):

    python benchmark/evaluator.py score benchmark/sample.jsonl
    python benchmark/evaluator.py compare benchmark/sample.jsonl benchmark/sample.jsonl
    python -m unittest discover -s benchmark -v

Замените sample.jsonl на экспортированные реальные CPU и accelerator JSONL. Файл результатов должен содержать один run и config. test fixture должен вернуть NOT_PROVEN. Скрипт offline, без сети, без вызова моделей, без eval/exec.

## JSONL v1

Схема: [benchmark/result.schema.json](../benchmark/result.schema.json). Каждый непустой ряд один завершённый case_id/repeat, без двойников. Поля model_sha256, corpus_sha256 — 64 lowercase hex; corpus checksum = SHA256 raw bytes benchmark/cases.json. device_id не содержит серийный номер, достаточно случайного стабильного ID на одну тестовую сессию. config_id = SHA-256 канонического JSON настроек (включая template, tokenizer, runtime flags, sampling, context, seed и max_tokens; без backend и идентификатора run). Имя и версия runtime одинаковы при прямом сравении. Отдельный manifest config хранится вместе с результатами. synthetic обязательно bool; false только для реальных измерений. status ok/error/timeout/cancelled/truncated; записать failure, не выбрасывать её из набора. backend_actual — фактический backend cpu/gpu/npu/hybrid/unknown; fallback true при незапланированном исполнении в другом backend. Никаких секретов, токенов и персональных запросов в публичном repo.

Метрики: elapsed_ms измерен от отправки до полного завершения; ttft_ms до первого токена; decode_ms от первого до последнего токена; output_tokens включает первый; tok/s = (output_tokens−1)*1000/decode_ms. peak_pss_mib = максимум PSS (MiB), min_available_mib = минимум Android availableMemory, thermal_max = none/light/moderate/severe/critical/emergency/shutdown. Отсутствующую метрику записать null, никогда не 0. energy_mwh — измерение только если доступен счётчик, иначе null. Системные счётчики не доказывают потребление NPU. JSON parser проверяет обязательные поля, частично валидирует числовые метрики; не заменяет проверку sampler config и backend logs.

## Критерий допуска, не сертификат

compare выдаёт PRELIMINARY_PASS только при полном парном наборе из 180 rows на каждый backend, реальных measured flags, совпадении устройства/модели/runtime/config/corpus, отсутствии ошибок/fallback, качестве >=26 из 36 и не более одного потерянного правильного ответа vs CPU, отсутствии новых malformed, полном наборе метрик, median decode >=1.25x либо median TTFT/end-to-end <=0.8x, p95 elapsed <=1.10x, peak PSS <=6656 MiB, min available >1536 MiB, thermal ниже severe. Все пороги — инженерные предложения; реальные значения не подменять fixture.

Обязательно вручную подтвердить реальные offload/driver профили, 20 минут нагрузки и скорость последних 5 минут >=75% первых 5 минут, 5 unload/reload/cancel, прохождение удержанного набора. PRELIMINARY_PASS не означает полный успех. NOT_PROVEN означает недостаточность доказательств, не обязательно отказ оборудования. Для разных моделей сравнить качество и latency отдельно; не ожидать same-model gate: выбирайте более крупную, только если +3 правильных из 36 и интерактивность разумна (ориентир >=8 tok/s, короткий warm TTFT <=3 s). Гибридную проверку делать после local-only и в отдельном эксперименте на отложенных запросах, с проверенным нулём расходов.
