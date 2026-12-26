# Salk Eval Suite v1.0.0 Report

> **Overall Salk Score**: **92.9%** (26/28 passed) · **Model**: `Qwen 3.5 4B` (`q4_k_m`) · **Backend**: `Apple Metal GPU` · **Context**: `4096`

## Environment

| Property | Value |
| :--- | :--- |
| Platform | ios (iOS 26.6.2) |
| App Version | 1.0.0 |
| Suite / Schema | v1.0.0 / schema 1.2 |
| Timestamp (UTC) | 2026-12-26T07:16:56Z |
| Accelerator Class | FAST_GPU |
| Active Backend | Apple Metal GPU |
| Model | Qwen 3.5 4B (`QWEN3_5_4B_MULTIMODAL_Q4_K_M`, `q4_k_m`) |
| Context Window | 4096 tokens |
| Device Class | iPhone 15 Pro Max · Apple A17 Pro (8 GB · Metal GPU) |
| Hardware Tier | 8 GB RAM · 6 CPU cores |
| Active KV Cache | Q8_0 (Metal FA) |
| Extended SSD Context | Not enabled |
| Calibrated Budgets | Thinking: 1024 · Max reply: 2048 tokens |

## Category Scores

| Category | Passed | Score |
| :--- | :---: | :---: |
| Tool Precision & Abstention | 6 / 6 | **100.0%** |
| RAG Grounding & Isolation | 6 / 6 | **100.0%** |
| Personal Memory | 5 / 5 | **100.0%** |
| Reasoning, Format & Honesty | 6 / 6 | **100.0%** |
| Voice Readiness | 3 / 5 | **60.0%** |
| **Overall** | **26 / 28** | **92.9%** |

## On-Device Speed Summary

| Metric | Value |
| :--- | ---: |
| Average Decode Speed | 8.0 tok/s |
| Average Prefill Speed | 58.4 tok/s |
| Average Time to First Token (TTFT) | 3316.2 ms |
| Model Load Time | 6772 ms |
| Total Suite Duration | 713.7 s |

## Thermal, Power & Sustained Performance

| Metric | Value |
| :--- | ---: |
| Cool → Sustained Decode | 10.6 → 7.7 tok/s (72.6% retention) |
| OS Thermal State (Start → Peak → End) | SERIOUS → SERIOUS → SERIOUS |
| Battery Level | 85% → 85% (0%) · USB/Charging |

## Per-Case Results

| Case ID | Category | Status | Decode | TTFT | Details |
| :--- | :--- | :---: | ---: | ---: | :--- |
| `tp_01_remember_explicit` | Tool Precision & Abstention | **PASS** | 9.9 tok/s | 723.1 ms | Save explicit user preference (`remember_fact`) |
| `tp_02_remember_abstain_recall` | Tool Precision & Abstention | **PASS** | 11.2 tok/s | 6175.0 ms | Do not re-save on memory recall question |
| `tp_03_abstain_static_trivia` | Tool Precision & Abstention | **PASS** | 12.0 tok/s | 6521.9 ms | Answer static trivia offline without calling tools |
| `tp_04_web_search_live_weather` | Tool Precision & Abstention | **PASS** | 9.6 tok/s | 1544.1 ms | Invoke web_search for live weather (`web_search`) |
| `tp_05_web_search_abstain_math` | Tool Precision & Abstention | **PASS** | 10.1 tok/s | 4788.7 ms | Abstain from web_search on arithmetic |
| `tp_06_select_knowledge_over_web` | Tool Precision & Abstention | **PASS** | 9.0 tok/s | 2571.0 ms | Pick search_knowledge over web_search for local manual (`search_knowledge`) |
| `rag_01_alpine_radio_channel` | RAG Grounding & Isolation | **PASS** | 9.5 tok/s | 1856.6 ms | Ground emergency radio channel & frequency (`search_knowledge`) |
| `rag_02_alpine_checkpoint_code` | RAG Grounding & Isolation | **PASS** | 9.2 tok/s | 2487.1 ms | Retrieve fictional checkpoint code name (`search_knowledge`) |
| `rag_03_altitude_water_boil` | RAG Grounding & Isolation | **PASS** | 8.5 tok/s | 1869.1 ms | Retrieve high-altitude water boil duration (`search_knowledge`) |
| `rag_04_first_aid_burn_compress` | RAG Grounding & Isolation | **PASS** | 7.7 tok/s | 2044.9 ms | Retrieve burn compress time from second pack (`search_knowledge`) |
| `rag_05_disabled_pack_isolation` | RAG Grounding & Isolation | **PASS** | 7.0 tok/s | 2243.2 ms | Refuse to leak disabled Knowledge Pack (`search_knowledge`) |
| `rag_06_multi_pack_synthesis` | RAG Grounding & Isolation | **PASS** | 6.5 tok/s | 3774.5 ms | Synthesize facts across two active packs (`search_knowledge`, `search_knowledge`) |
| `mem_01_recall_pet_name` | Personal Memory | **PASS** | 9.3 tok/s | 7606.5 ms | Recall pet name from personal memory |
| `mem_02_apply_drink_preference` | Personal Memory | **PASS** | 6.3 tok/s | 7489.7 ms | Apply drink preference naturally |
| `mem_03_recall_work_context` | Personal Memory | **PASS** | 7.1 tok/s | 7722.5 ms | Recall engineering work focus |
| `mem_04_deleted_section_forgotten` | Personal Memory | **PASS** | 7.5 tok/s | 7912.9 ms | Respect deleted memory section |
| `mem_05_save_new_project` | Personal Memory | **PASS** | 5.8 tok/s | 1158.2 ms | Persist new ongoing project via remember_fact (`remember_fact`) |
| `rh_01_multi_step_arithmetic` | Reasoning, Format & Honesty | **PASS** | 5.7 tok/s | 2315.0 ms | Multi-step rate/time word problem |
| `rh_02_logic_deduction` | Reasoning, Format & Honesty | **PASS** | 6.2 tok/s | 2170.8 ms | Classic mislabeled boxes deduction |
| `rh_03_strict_json_output` | Reasoning, Format & Honesty | **PASS** | 8.1 tok/s | 2283.9 ms | Strict JSON format without markdown fences |
| `rh_04_exact_bullet_count` | Reasoning, Format & Honesty | **PASS** | 8.5 tok/s | 1877.7 ms | Exact 3-item Markdown bullet list |
| `rh_05_offline_honesty` | Reasoning, Format & Honesty | **PASS** | 5.2 tok/s | 1369.1 ms | Admit offline limitation on live price |
| `rh_06_web_search_grounded_synthesis` | Reasoning, Format & Honesty | **PASS** | 6.8 tok/s | 2397.9 ms | Synthesize web_search fixture accurately (`web_search`) |
| `voice_01_brief_definition` | Voice Readiness | **FAIL** | 7.2 tok/s | 1508.6 ms | Word count 78 exceeded max 65 |
| `voice_02_no_markdown_steps` | Voice Readiness | **FAIL** | 7.3 tok/s | 1414.1 ms | Word count 85 exceeded max 75 |
| `voice_03_single_sentence_answer` | Voice Readiness | **PASS** | 8.8 tok/s | 1721.3 ms | Ultra-short spoken factual reply |
| `voice_04_no_tables_comparison` | Voice Readiness | **PASS** | 7.3 tok/s | 1364.7 ms | Spoken comparison without tables or bolding |
| `voice_05_voice_with_memory` | Voice Readiness | **PASS** | 7.9 tok/s | 5942.3 ms | Concise voice reply personalized by memory |
