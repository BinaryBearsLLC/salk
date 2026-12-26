---
name: Community Benchmark Submission
about: Share a sanitized Salk Eval Suite v1.0.0 (schema v1.2) device run
title: "[Benchmark]: <Device / SoC> (<RAM> GB · <Backend>)"
labels: ["benchmark"]
---

## Hardware & Runtime Summary

- **Public Hardware Label**: (e.g., `Pixel 9 Pro · Tensor G4 (16 GB · GPU)`)
- **Platform & OS**: (e.g., `Android 16`, `iOS 18.5`)
- **RAM Tier**: (e.g., `8 GB`, `12 GB`, `16 GB`)
- **Active Backend & KV Cache**: (e.g., `Hexagon NPU`, `Apple Metal Q8_0 FA`, `TurboQuant TBQ4/PQ4 FA`)
- **Model Tested**: (default: `Qwen 3.5 4B Q4_K_M`)

## Headline Results (`schemaVersion = "1.2"`)

- **Overall Eval Score**: `XX.X% (XX / 28)`
- **Cool → Sustained Decode**: `XX.X → XX.X tok/s` (`XX.X%` retention)
- **Avg Prefill / Avg TTFT**: `XX.X tok/s` / `XXX ms`
- **Thermal / Power Notes**: (e.g., peak battery temp, OS thermal state, USB vs Battery)

## Sanitized Baseline Checklist

- [ ] Generated using `Salk Eval Suite v1.0.0` (`schemaVersion = "1.2"`)
- [ ] Attached or linked sanitized `.json` and `.md` output files
- [ ] Confirmed **zero** device serial numbers, UDIDs, personal names, LAN IPs, or local filesystem paths in the attached files
