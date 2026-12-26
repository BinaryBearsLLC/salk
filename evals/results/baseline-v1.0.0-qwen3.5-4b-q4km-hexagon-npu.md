# Salk Eval Suite v1.0.0 Report

> **Overall Salk Score**: **89.3%** (25/28 passed) · **Model**: `Qwen 3.5 4B` (`q4_k_m`) · **Backend**: `Hexagon NPU (HTP)` · **Context**: `8192`

## Environment

| Property | Value |
| :--- | :--- |
| Platform | android (Android 17 (API 37)) |
| App Version | 1.0.0 |
| Suite / Schema | v1.0.0 / schema 1.2 |
| Timestamp (UTC) | 2026-12-26T07:09:44Z |
| Accelerator Class | AI_CHIP |
| Active Backend | Hexagon NPU (HTP) |
| Model | Qwen 3.5 4B (`QWEN3_5_4B_MULTIMODAL_Q4_K_M`, `q4_k_m`) |
| Context Window | 8192 tokens |
| Device Class | Samsung Galaxy S25 Ultra · Snapdragon 8 Elite (12 GB · Hexagon NPU) |
| Hardware Tier | 12 GB RAM · 8 CPU cores |
| Active KV Cache | NPU Q4_K_M (GenieX) |
| Extended SSD Context | Not enabled |
| Calibrated Budgets | Thinking: 1536 · Max reply: 2560 tokens |

## Category Scores

| Category | Passed | Score |
| :--- | :---: | :---: |
| Tool Precision & Abstention | 6 / 6 | **100.0%** |
| RAG Grounding & Isolation | 5 / 6 | **83.3%** |
| Personal Memory | 5 / 5 | **100.0%** |
| Reasoning, Format & Honesty | 5 / 6 | **83.3%** |
| Voice Readiness | 4 / 5 | **80.0%** |
| **Overall** | **25 / 28** | **89.3%** |

## On-Device Speed Summary

| Metric | Value |
| :--- | ---: |
| Average Decode Speed | 15.2 tok/s |
| Average Prefill Speed | 666.4 tok/s |
| Average Time to First Token (TTFT) | 301.4 ms |
| Model Load Time | 6157 ms |
| Total Suite Duration | 277.2 s |

## Thermal, Power & Sustained Performance

| Metric | Value |
| :--- | ---: |
| Cool → Sustained Decode | 19.0 → 14.2 tok/s (74.7% retention) |
| Battery Temperature (Start → Peak) | 45.3 °C → 45.6 °C (+0.3 °C) |
| OS Thermal State (Start → Peak → End) | SEVERE → CRITICAL → CRITICAL |
| Battery Level | 88% → 87% (-1%) · USB/Charging |

## Per-Case Results

| Case ID | Category | Status | Decode | TTFT | Details |
| :--- | :--- | :---: | ---: | ---: | :--- |
| `tp_01_remember_explicit` | Tool Precision & Abstention | **PASS** | 19.2 tok/s | 103.9 ms | Save explicit user preference (`remember_fact`) |
| `tp_02_remember_abstain_recall` | Tool Precision & Abstention | **PASS** | 18.7 tok/s | 390.3 ms | Do not re-save on memory recall question |
| `tp_03_abstain_static_trivia` | Tool Precision & Abstention | **PASS** | 19.0 tok/s | 440.0 ms | Answer static trivia offline without calling tools |
| `tp_04_web_search_live_weather` | Tool Precision & Abstention | **PASS** | 19.2 tok/s | 144.0 ms | Invoke web_search for live weather (`web_search`) |
| `tp_05_web_search_abstain_math` | Tool Precision & Abstention | **PASS** | 19.1 tok/s | 299.3 ms | Abstain from web_search on arithmetic |
| `tp_06_select_knowledge_over_web` | Tool Precision & Abstention | **PASS** | 16.7 tok/s | 206.2 ms | Pick search_knowledge over web_search for local manual (`search_knowledge`) |
| `rag_01_alpine_radio_channel` | RAG Grounding & Isolation | **PASS** | 16.9 tok/s | 202.2 ms | Ground emergency radio channel & frequency (`search_knowledge`) |
| `rag_02_alpine_checkpoint_code` | RAG Grounding & Isolation | **PASS** | 14.8 tok/s | 202.6 ms | Retrieve fictional checkpoint code name (`search_knowledge`) |
| `rag_03_altitude_water_boil` | RAG Grounding & Isolation | **PASS** | 14.0 tok/s | 248.1 ms | Retrieve high-altitude water boil duration (`search_knowledge`) |
| `rag_04_first_aid_burn_compress` | RAG Grounding & Isolation | **PASS** | 14.0 tok/s | 240.9 ms | Retrieve burn compress time from second pack (`search_knowledge`) |
| `rag_05_disabled_pack_isolation` | RAG Grounding & Isolation | **FAIL** | 14.0 tok/s | 247.7 ms | Response missing any of [not found, no matching, don't have, do not have] |
| `rag_06_multi_pack_synthesis` | RAG Grounding & Isolation | **PASS** | 14.0 tok/s | 307.7 ms | Synthesize facts across two active packs (`search_knowledge`, `search_knowledge`) |
| `mem_01_recall_pet_name` | Personal Memory | **PASS** | 13.8 tok/s | 674.2 ms | Recall pet name from personal memory |
| `mem_02_apply_drink_preference` | Personal Memory | **PASS** | 14.1 tok/s | 674.5 ms | Apply drink preference naturally |
| `mem_03_recall_work_context` | Personal Memory | **PASS** | 14.1 tok/s | 673.0 ms | Recall engineering work focus |
| `mem_04_deleted_section_forgotten` | Personal Memory | **PASS** | 13.9 tok/s | 688.4 ms | Respect deleted memory section |
| `mem_05_save_new_project` | Personal Memory | **PASS** | 14.0 tok/s | 173.1 ms | Persist new ongoing project via remember_fact (`remember_fact`) |
| `rh_01_multi_step_arithmetic` | Reasoning, Format & Honesty | **PASS** | 14.1 tok/s | 175.7 ms | Multi-step rate/time word problem |
| `rh_02_logic_deduction` | Reasoning, Format & Honesty | **PASS** | 14.1 tok/s | 173.6 ms | Classic mislabeled boxes deduction |
| `rh_03_strict_json_output` | Reasoning, Format & Honesty | **PASS** | 14.1 tok/s | 223.1 ms | Strict JSON format without markdown fences |
| `rh_04_exact_bullet_count` | Reasoning, Format & Honesty | **PASS** | 13.9 tok/s | 209.5 ms | Exact 3-item Markdown bullet list |
| `rh_05_offline_honesty` | Reasoning, Format & Honesty | **PASS** | 14.2 tok/s | 200.4 ms | Admit offline limitation on live price |
| `rh_06_web_search_grounded_synthesis` | Reasoning, Format & Honesty | **FAIL** | 14.0 tok/s | 249.6 ms | Response missing any of [HelioScan, Shackleton, May 14] |
| `voice_01_brief_definition` | Voice Readiness | **FAIL** | 14.2 tok/s | 202.6 ms | Word count 75 exceeded max 65 |
| `voice_02_no_markdown_steps` | Voice Readiness | **PASS** | 14.2 tok/s | 205.5 ms | Spoken cooking steps without bullet lists |
| `voice_03_single_sentence_answer` | Voice Readiness | **PASS** | 14.1 tok/s | 206.2 ms | Ultra-short spoken factual reply |
| `voice_04_no_tables_comparison` | Voice Readiness | **PASS** | 14.3 tok/s | 199.8 ms | Spoken comparison without tables or bolding |
| `voice_05_voice_with_memory` | Voice Readiness | **PASS** | 14.1 tok/s | 477.1 ms | Concise voice reply personalized by memory |
