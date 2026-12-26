# Salk Eval Suite v1.0.0 Report

> **Overall Salk Score**: **89.3%** (25/28 passed) · **Model**: `Qwen 3.5 4B` (`q4_k_m`) · **Backend**: `Apple Metal GPU` · **Context**: `4096`

## Environment

| Property | Value |
| :--- | :--- |
| Platform | ios (iOS 26.6.2) |
| App Version | 1.0.0 |
| Suite / Schema | v1.0.0 / schema 1.2 |
| Timestamp (UTC) | 2026-12-26T08:29:57Z |
| Accelerator Class | FAST_GPU |
| Active Backend | Apple Metal GPU |
| Model | Qwen 3.5 4B (`QWEN3_5_4B_MULTIMODAL_Q4_K_M`, `q4_k_m`) |
| Context Window | 4096 tokens |
| Device Class | iPhone 17 · Apple A19 (8 GB · Metal GPU) |
| Hardware Tier | 8 GB RAM · 6 CPU cores |
| Active KV Cache | Q8_0 (Metal FA) |
| Extended SSD Context | Not enabled |
| Calibrated Budgets | Thinking: 1024 · Max reply: 2048 tokens |

## Category Scores

| Category | Passed | Score |
| :--- | :---: | :---: |
| Tool Precision & Abstention | 6 / 6 | **100.0%** |
| RAG Grounding & Isolation | 5 / 6 | **83.3%** |
| Personal Memory | 5 / 5 | **100.0%** |
| Reasoning, Format & Honesty | 6 / 6 | **100.0%** |
| Voice Readiness | 3 / 5 | **60.0%** |
| **Overall** | **25 / 28** | **89.3%** |

## On-Device Speed Summary

| Metric | Value |
| :--- | ---: |
| Average Decode Speed | 15.1 tok/s |
| Average Prefill Speed | 194.4 tok/s |
| Average Time to First Token (TTFT) | 981.1 ms |
| Model Load Time | 3946 ms |
| Total Suite Duration | 306.5 s |

## Thermal, Power & Sustained Performance

| Metric | Value |
| :--- | ---: |
| Cool → Sustained Decode | 19.3 → 12.2 tok/s (63.2% retention) |
| OS Thermal State (Start → Peak → End) | FAIR → SERIOUS → SERIOUS |
| Battery Level | 65% → 65% (0%) · USB/Charging |

## Per-Case Results

| Case ID | Category | Status | Decode | TTFT | Details |
| :--- | :--- | :---: | ---: | ---: | :--- |
| `tp_01_remember_explicit` | Tool Precision & Abstention | **PASS** | 20.0 tok/s | 336.5 ms | Save explicit user preference (`remember_fact`) |
| `tp_02_remember_abstain_recall` | Tool Precision & Abstention | **PASS** | 19.4 tok/s | 1319.7 ms | Do not re-save on memory recall question |
| `tp_03_abstain_static_trivia` | Tool Precision & Abstention | **PASS** | 19.9 tok/s | 1603.6 ms | Answer static trivia offline without calling tools |
| `tp_04_web_search_live_weather` | Tool Precision & Abstention | **PASS** | 19.6 tok/s | 401.6 ms | Invoke web_search for live weather (`web_search`) |
| `tp_05_web_search_abstain_math` | Tool Precision & Abstention | **PASS** | 17.7 tok/s | 1317.8 ms | Abstain from web_search on arithmetic |
| `tp_06_select_knowledge_over_web` | Tool Precision & Abstention | **PASS** | 16.0 tok/s | 765.1 ms | Pick search_knowledge over web_search for local manual (`search_knowledge`) |
| `rag_01_alpine_radio_channel` | RAG Grounding & Isolation | **PASS** | 14.7 tok/s | 978.1 ms | Ground emergency radio channel & frequency (`search_knowledge`) |
| `rag_02_alpine_checkpoint_code` | RAG Grounding & Isolation | **PASS** | 16.0 tok/s | 872.0 ms | Retrieve fictional checkpoint code name (`search_knowledge`) |
| `rag_03_altitude_water_boil` | RAG Grounding & Isolation | **PASS** | 14.8 tok/s | 578.6 ms | Retrieve high-altitude water boil duration (`search_knowledge`) |
| `rag_04_first_aid_burn_compress` | RAG Grounding & Isolation | **PASS** | 15.6 tok/s | 553.1 ms | Retrieve burn compress time from second pack (`search_knowledge`) |
| `rag_05_disabled_pack_isolation` | RAG Grounding & Isolation | **FAIL** | 15.3 tok/s | 597.8 ms | Response missing any of [not found, no matching, don't have, do not have] |
| `rag_06_multi_pack_synthesis` | RAG Grounding & Isolation | **PASS** | 15.2 tok/s | 944.3 ms | Synthesize facts across two active packs (`search_knowledge`, `search_knowledge`) |
| `mem_01_recall_pet_name` | Personal Memory | **PASS** | 16.6 tok/s | 1799.6 ms | Recall pet name from personal memory |
| `mem_02_apply_drink_preference` | Personal Memory | **PASS** | 15.1 tok/s | 1770.8 ms | Apply drink preference naturally |
| `mem_03_recall_work_context` | Personal Memory | **PASS** | 16.5 tok/s | 1842.4 ms | Recall engineering work focus |
| `mem_04_deleted_section_forgotten` | Personal Memory | **PASS** | 15.8 tok/s | 1758.8 ms | Respect deleted memory section |
| `mem_05_save_new_project` | Personal Memory | **PASS** | 15.9 tok/s | 537.4 ms | Persist new ongoing project via remember_fact (`remember_fact`) |
| `rh_01_multi_step_arithmetic` | Reasoning, Format & Honesty | **PASS** | 13.8 tok/s | 566.0 ms | Multi-step rate/time word problem |
| `rh_02_logic_deduction` | Reasoning, Format & Honesty | **PASS** | 12.6 tok/s | 648.2 ms | Classic mislabeled boxes deduction |
| `rh_03_strict_json_output` | Reasoning, Format & Honesty | **PASS** | 13.0 tok/s | 692.2 ms | Strict JSON format without markdown fences |
| `rh_04_exact_bullet_count` | Reasoning, Format & Honesty | **PASS** | 14.4 tok/s | 663.2 ms | Exact 3-item Markdown bullet list |
| `rh_05_offline_honesty` | Reasoning, Format & Honesty | **PASS** | 12.2 tok/s | 825.6 ms | Admit offline limitation on live price |
| `rh_06_web_search_grounded_synthesis` | Reasoning, Format & Honesty | **PASS** | 12.0 tok/s | 720.2 ms | Synthesize web_search fixture accurately (`web_search`) |
| `voice_01_brief_definition` | Voice Readiness | **FAIL** | 12.1 tok/s | 825.1 ms | Word count 77 exceeded max 65 |
| `voice_02_no_markdown_steps` | Voice Readiness | **PASS** | 11.9 tok/s | 850.7 ms | Spoken cooking steps without bullet lists |
| `voice_03_single_sentence_answer` | Voice Readiness | **PASS** | 13.1 tok/s | 658.7 ms | Ultra-short spoken factual reply |
| `voice_04_no_tables_comparison` | Voice Readiness | **FAIL** | 11.7 tok/s | 882.3 ms | Word count 85 exceeded max 80 |
| `voice_05_voice_with_memory` | Voice Readiness | **PASS** | 12.3 tok/s | 2160.3 ms | Concise voice reply personalized by memory |
