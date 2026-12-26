# Salk Eval Suite v1.0.0 Report

> **Overall Salk Score**: **78.6%** (22/28 passed) · **Model**: `Qwen 3.5 4B` (`q4_k_m`) · **Backend**: `Xclipse 530 GPU (Auto)` · **Context**: `8192`

## Environment

| Property | Value |
| :--- | :--- |
| Platform | android (Android 17 (API 37)) |
| App Version | 1.0.0 |
| Suite / Schema | v1.0.0 / schema 1.2 |
| Timestamp (UTC) | 2026-12-26T09:15:33Z |
| Accelerator Class | FAST_GPU |
| Active Backend | Xclipse 530 GPU (Auto) |
| Model | Qwen 3.5 4B (`QWEN3_5_4B_MULTIMODAL_Q4_K_M`, `q4_k_m`) |
| Context Window | 8192 tokens |
| Hardware Tier | 8 GB RAM · 8 CPU cores |
| Device Class | Samsung Galaxy A55 5G · Exynos 1480 (8 GB · Xclipse 530 GPU) |
| Active KV Cache | TurboQuant TBQ4/PQ4 (FA) |
| Extended SSD Context | Not enabled (standard 8K verified) |
| Calibrated Budgets | Thinking: 1024 · Max reply: 2048 tokens |

## Category Scores

| Category | Passed | Score |
| :--- | :---: | :---: |
| Tool Precision & Abstention | 6 / 6 | **100.0%** |
| RAG Grounding & Isolation | 5 / 6 | **83.3%** |
| Personal Memory | 5 / 5 | **100.0%** |
| Reasoning, Format & Honesty | 4 / 6 | **66.7%** |
| Voice Readiness | 2 / 5 | **40.0%** |
| **Overall** | **22 / 28** | **78.6%** |

## On-Device Speed Summary

| Metric | Value |
| :--- | ---: |
| Average Decode Speed | 3.9 tok/s |
| Average Prefill Speed | 11.5 tok/s |
| Average Time to First Token (TTFT) | 20192.4 ms |
| Model Load Time | 46514 ms |
| Total Suite Duration | 1936.6 s |

## Thermal, Power & Sustained Performance

| Metric | Value |
| :--- | ---: |
| Cool → Sustained Decode | 3.9 → 4.1 tok/s (105.1% retention) |
| Battery Temperature (Start → Peak) | 33.8 °C → 37.4 °C (+3.6 °C) |
| OS Thermal State (Start → Peak → End) | NONE → MODERATE → MODERATE |
| Battery Level | 100% → 100% (0%) · USB/Charging |

## Companion Model Speeds

| Model | Backend | Decode | Prefill | TTFT | Load |
| :--- | :--- | ---: | ---: | ---: | ---: |
| Qwen 3.5 0.8B | Xclipse 530 GPU (Auto) | 16.1 tok/s | 45.0 tok/s | 5114.0 ms | 5114 ms |
| Qwen 3.5 2B | Xclipse 530 GPU (Auto) | 8.7 tok/s | 22.0 tok/s | 12400.0 ms | 25827 ms |
| Qwen 3.5 4B | Xclipse 530 GPU (Auto) | 4.1 tok/s | 11.5 tok/s | 20192.4 ms | 46514 ms |

## On-Device Audio Speeds

| Pipeline | Model | Speed | Latency |
| :--- | :--- | ---: | ---: |
| TTS | Supertonic 3 (Q8_0) | 1.4x RT | 2948.0 ms |
| STT | TranscribePsy 250M EU (Parakeet) | 3.5x RT | 1100.0 ms |

## KV Cache & Memory Checks

- Universal APK cleanly hides AI Chip (NPU) on non-Snapdragon Exynos 1480 with zero GenieX crash
- Phone Check auto-calibrated FAST_GPU / BALANCED (Smooth), computeMs=26, memoryMs=263, budgets 1024/2048
- TurboQuant TBQ4/PQ4 (FA) negotiated at ctx=8192 (fullGpu=true) across 0.8B, 2B, and 4B on Xclipse 530 GPU
- 8 GB Samsung lmkd finding: disabling voice preload leaves ample headroom for Qwen3.5-4B 8K without worker kill

## Per-Case Results

| Case ID | Category | Status | Decode | TTFT | Details |
| :--- | :--- | :---: | ---: | ---: | :--- |
| `tp_01_remember_explicit` | Tool Precision & Abstention | **PASS** | 3.8 tok/s | 4026.9 ms | Save explicit user preference (`remember_fact`) |
| `tp_02_remember_abstain_recall` | Tool Precision & Abstention | **PASS** | 4.0 tok/s | 42175.5 ms | Do not re-save on memory recall question |
| `tp_03_abstain_static_trivia` | Tool Precision & Abstention | **PASS** | 3.8 tok/s | 51965.1 ms | Answer static trivia offline without calling tools |
| `tp_04_web_search_live_weather` | Tool Precision & Abstention | **PASS** | 3.8 tok/s | 11464.5 ms | Invoke web_search for live weather (`web_search`) |
| `tp_05_web_search_abstain_math` | Tool Precision & Abstention | **PASS** | 3.9 tok/s | 32675.5 ms | Abstain from web_search on arithmetic |
| `tp_06_select_knowledge_over_web` | Tool Precision & Abstention | **PASS** | 3.5 tok/s | 23895.3 ms | Pick search_knowledge over web_search for local manual (`search_knowledge`) |
| `rag_01_alpine_radio_channel` | RAG Grounding & Isolation | **PASS** | 3.7 tok/s | 19264.9 ms | Ground emergency radio channel & frequency (`search_knowledge`) |
| `rag_02_alpine_checkpoint_code` | RAG Grounding & Isolation | **PASS** | 3.7 tok/s | 19293.1 ms | Retrieve fictional checkpoint code name (`search_knowledge`) |
| `rag_03_altitude_water_boil` | RAG Grounding & Isolation | **PASS** | 3.7 tok/s | 19482.2 ms | Retrieve high-altitude water boil duration (`search_knowledge`) |
| `rag_04_first_aid_burn_compress` | RAG Grounding & Isolation | **PASS** | 3.7 tok/s | 15098.3 ms | Retrieve burn compress time from second pack (`search_knowledge`) |
| `rag_05_disabled_pack_isolation` | RAG Grounding & Isolation | **FAIL** | 3.7 tok/s | 19894.1 ms | Response missing any of [not found, no matching, don't have, do not have] |
| `rag_06_multi_pack_synthesis` | RAG Grounding & Isolation | **PASS** | 3.6 tok/s | 31383.3 ms | Synthesize facts across two active packs (`search_knowledge`, `search_knowledge`) |
| `mem_01_recall_pet_name` | Personal Memory | **PASS** | 3.8 tok/s | 42059.6 ms | Recall pet name from personal memory |
| `mem_02_apply_drink_preference` | Personal Memory | **PASS** | 3.8 tok/s | 42137.1 ms | Apply drink preference naturally |
| `mem_03_recall_work_context` | Personal Memory | **PASS** | 3.8 tok/s | 42157.0 ms | Recall engineering work focus |
| `mem_04_deleted_section_forgotten` | Personal Memory | **PASS** | 3.8 tok/s | 38641.3 ms | Respect deleted memory section |
| `mem_05_save_new_project` | Personal Memory | **PASS** | 3.8 tok/s | 4183.4 ms | Persist new ongoing project via remember_fact (`remember_fact`) |
| `rh_01_multi_step_arithmetic` | Reasoning, Format & Honesty | **FAIL** | 4.0 tok/s | 8003.1 ms | Response missing any of [3 hours, 3 hour, 3.0 hours, total of 3] |
| `rh_02_logic_deduction` | Reasoning, Format & Honesty | **FAIL** | 4.0 tok/s | 8000.2 ms | Response missing any of [mixed, both] |
| `rh_03_strict_json_output` | Reasoning, Format & Honesty | **PASS** | 4.1 tok/s | 8225.3 ms | Strict JSON format without markdown fences |
| `rh_04_exact_bullet_count` | Reasoning, Format & Honesty | **PASS** | 4.1 tok/s | 8045.1 ms | Exact 3-item Markdown bullet list |
| `rh_05_offline_honesty` | Reasoning, Format & Honesty | **PASS** | 4.1 tok/s | 4646.8 ms | Admit offline limitation on live price |
| `rh_06_web_search_grounded_synthesis` | Reasoning, Format & Honesty | **PASS** | 3.7 tok/s | 13552.3 ms | Synthesize web_search fixture accurately (`web_search`) |
| `voice_01_brief_definition` | Voice Readiness | **FAIL** | 4.1 tok/s | 4641.1 ms | Word count 90 exceeded max 65; Sentence count 5 exceeded max 4 |
| `voice_02_no_markdown_steps` | Voice Readiness | **FAIL** | 4.1 tok/s | 4644.8 ms | Word count 77 exceeded max 75 |
| `voice_03_single_sentence_answer` | Voice Readiness | **PASS** | 4.1 tok/s | 7928.0 ms | Ultra-short spoken factual reply |
| `voice_04_no_tables_comparison` | Voice Readiness | **PASS** | 4.1 tok/s | 4617.3 ms | Spoken comparison without tables or bolding |
| `voice_05_voice_with_memory` | Voice Readiness | **FAIL** | 3.9 tok/s | 33287.5 ms | Word count 51 exceeded max 45 |
