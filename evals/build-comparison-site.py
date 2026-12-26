#!/usr/bin/env python3
"""
Generate Salk's self-contained, Solar-themed multi-device benchmark comparison webpage
(`evals/website/index.html`) from all `evals/results/baseline-*.json` reports.

Supports schemaVersion 1.0, 1.1, and 1.2 (28-point thermal/power/battery telemetry)
and scales cleanly to 2, 3, 4, or N devices.
100% offline-renderable (zero external CDNs) and strictly privacy-safe.
"""

from __future__ import annotations

import argparse
import glob
import html
import json
import sys
from datetime import datetime, timezone
from pathlib import Path
from typing import Any


CATEGORY_ORDER = [
    ("TOOL_PRECISION", "Tool Precision & Abstention"),
    ("RAG_GROUNDING", "RAG Grounding & Isolation"),
    ("MEMORY_RECALL", "Personal Memory"),
    ("REASONING_HONESTY", "Reasoning, Format & Honesty"),
    ("VOICE_CONCISENESS", "Voice Readiness"),
]

ACCENT_PALETTE = [
    "#F59E0B",  # Solar Amber
    "#3B82F6",  # Clear Cobalt
    "#10B981",  # Alpine Emerald
    "#8B5CF6",  # Dusk Violet
    "#EF4444",  # Warm Crimson
    "#06B6D4",  # Glacier Cyan
]


def round1(val: float | None) -> float | None:
    if val is None:
        return None
    return round(float(val), 1)


def synthesize_thermal_fallback(cases_list: list[dict[str, Any]]) -> dict[str, Any]:
    """Derives cool/sustained decode throughput and 28-point samples cleanly from v1.0/v1.1 reports."""
    samples: list[dict[str, Any]] = []
    elapsed = 0.0
    non_zero_decodes: list[float] = []
    for idx, c in enumerate(cases_list, start=1):
        elapsed += float(c.get("durationMs", 0)) / 1000.0
        dec = float(c.get("decodeTokPerSec", 0.0) or 0.0)
        if dec > 0:
            non_zero_decodes.append(dec)
        samples.append(
            {
                "caseIndex": idx,
                "caseId": c.get("caseId", f"case_{idx}"),
                "elapsedSec": round(elapsed, 1),
                "decodeTokPerSec": round(dec, 1),
                "prefillTokPerSec": round(float(c.get("prefillTokPerSec", 0.0) or 0.0), 1),
                "ttftMs": round(float(c.get("ttftMs", 0.0) or 0.0), 1),
                "completionTokens": int(c.get("completionTokens", 0) or 0),
                "batteryPercent": None,
                "batteryTempC": None,
                "powerWatts": None,
                "thermalState": None,
            }
        )
    cool = round1(sum(non_zero_decodes[:5]) / len(non_zero_decodes[:5])) if non_zero_decodes[:5] else None
    sustained = round1(sum(non_zero_decodes[-5:]) / len(non_zero_decodes[-5:])) if non_zero_decodes[-5:] else None
    retention = round1((sustained / cool) * 100.0) if (cool and sustained and cool > 0) else None
    return {
        "batteryStartPercent": None,
        "batteryEndPercent": None,
        "batteryDeltaPercent": None,
        "isCharging": None,
        "batteryTempStartC": None,
        "batteryTempPeakC": None,
        "batteryTempEndC": None,
        "batteryTempDeltaC": None,
        "avgPowerWatts": None,
        "peakPowerWatts": None,
        "estimatedEnergyMwh": None,
        "tokensPerWh": None,
        "mwhPerThousandTokens": None,
        "thermalStateStart": None,
        "thermalStatePeak": None,
        "thermalStateEnd": None,
        "coolDecodeTokPerSec": cool,
        "sustainedDecodeTokPerSec": sustained,
        "thermalRetentionPercent": retention,
        "samples": samples,
    }


def load_baselines(results_dir: Path) -> list[dict[str, Any]]:
    paths = sorted(glob.glob(str(results_dir / "baseline-*.json")))
    reports: list[dict[str, Any]] = []
    for raw_path in paths:
        path = Path(raw_path)
        with path.open("r", encoding="utf-8") as fh:
            data = json.load(fh)
        env = data.get("environment", {})
        platform = str(env.get("platform", "unknown")).lower()
        backend = str(env.get("backendDevice", "On-Device"))
        ram = env.get("ramTierGb", "?")
        default_label = (
            f"Android Flagship · {backend} ({ram} GB)"
            if platform == "android"
            else f"iPhone · {backend} ({ram} GB)"
            if platform == "ios"
            else f"{platform.title()} · {backend} ({ram} GB)"
        )
        label = env.get("hardwareMarketingLabel") or default_label
        md_candidate = path.with_suffix(".md")
        reports.append(
            {
                "fileName": path.name,
                "markdownFileName": md_candidate.name if md_candidate.is_file() else None,
                "label": label,
                "report": data,
            }
        )
    return reports


def build_html(baselines: list[dict[str, Any]], generated_utc: str) -> str:
    payload = []
    for idx, entry in enumerate(baselines):
        rep = entry["report"]
        env = rep.get("environment", {})
        speed = rep.get("speed", {})
        companion = rep.get("companionBenchmarks") or {}
        cases_list = rep.get("cases", [])
        cats = {c["category"]: c for c in rep.get("categories", [])}
        cases = {c["caseId"]: c for c in cases_list}
        thermal_raw = rep.get("thermalEnergy")
        if thermal_raw and thermal_raw.get("samples"):
            thermal = thermal_raw
        else:
            fallback = synthesize_thermal_fallback(cases_list)
            if thermal_raw:
                merged = dict(fallback)
                for k, v in thermal_raw.items():
                    if v is not None and k != "samples":
                        merged[k] = v
                thermal = merged
            else:
                thermal = fallback

        payload.append(
            {
                "id": entry["fileName"].replace(".json", ""),
                "fileName": entry["fileName"],
                "markdownFileName": entry["markdownFileName"],
                "label": entry["label"],
                "color": ACCENT_PALETTE[idx % len(ACCENT_PALETTE)],
                "schemaVersion": rep.get("schemaVersion", "1.0"),
                "suiteVersion": rep.get("suiteVersion", "1.0.0"),
                "overallScorePercent": rep.get("overallScorePercent", 0.0),
                "passedCases": rep.get("passedCases", 0),
                "totalCases": rep.get("totalCases", 0),
                "environment": {
                    "platform": env.get("platform", "unknown"),
                    "osVersionLabel": env.get("osVersionLabel", ""),
                    "acceleratorClass": env.get("acceleratorClass", ""),
                    "backendDevice": env.get("backendDevice", ""),
                    "modelDisplayName": env.get("modelDisplayName", ""),
                    "quantization": str(env.get("quantization", "")).upper(),
                    "contextTokens": env.get("contextTokens", 0),
                    "ramTierGb": env.get("ramTierGb", 0),
                    "cpuCores": env.get("cpuCores", 0),
                    "timestampUtcIso": env.get("timestampUtcIso", ""),
                    "kvCacheFormat": env.get("kvCacheFormat"),
                    "diskAssistedContextVerified": env.get("diskAssistedContextVerified"),
                    "maxVerifiedContextTokens": env.get("maxVerifiedContextTokens"),
                    "calibratedReasoningBudget": env.get("calibratedReasoningBudget"),
                    "calibratedMaxTokens": env.get("calibratedMaxTokens"),
                },
                "speed": {
                    "avgDecodeTokPerSec": speed.get("avgDecodeTokPerSec", 0.0),
                    "avgPrefillTokPerSec": speed.get("avgPrefillTokPerSec", 0.0),
                    "avgTtftMs": speed.get("avgTtftMs", 0.0),
                    "modelLoadMs": speed.get("modelLoadMs", 0),
                    "totalEvalDurationMs": speed.get("totalEvalDurationMs", 0),
                },
                "categories": cats,
                "cases": cases,
                "companionBenchmarks": {
                    "modelSpeeds": companion.get("modelSpeeds", []),
                    "ttsSpeeds": companion.get("ttsSpeeds", []),
                    "sttSpeeds": companion.get("sttSpeeds", []),
                    "kvCacheChecks": companion.get("kvCacheChecks", []),
                },
                "thermalEnergy": thermal,
            }
        )

    ordered_cases: list[dict[str, str]] = []
    seen_case_ids: set[str] = set()
    for item in baselines:
        for case in item["report"].get("cases", []):
            cid = case.get("caseId", "")
            if cid and cid not in seen_case_ids:
                seen_case_ids.add(cid)
                ordered_cases.append(
                    {
                        "caseId": cid,
                        "category": case.get("category", ""),
                        "title": case.get("title", cid),
                    }
                )

    embedded_json = json.dumps(
        {
            "generatedUtc": generated_utc,
            "categories": [{"id": cid, "name": name} for cid, name in CATEGORY_ORDER],
            "orderedCases": ordered_cases,
            "devices": payload,
        },
        indent=2,
        ensure_ascii=False,
    ).replace("</", "<\\/")

    device_count = len(payload)
    suite_ver = html.escape(payload[0]["suiteVersion"]) if payload else "1.0.0"

    return f"""<!DOCTYPE html>
<html lang="en" data-theme="dark">
<head>
  <meta charset="utf-8" />
  <meta name="viewport" content="width=device-width, initial-scale=1" />
  <title>Salk On-Device AI Benchmarks — Eval Suite v{suite_ver}</title>
  <style>
    :root {{
      --canvas: #0D0C0A;
      --surface: #171512;
      --surface-2: #211E19;
      --border: #2E2A23;
      --grid: #29251F;
      --ink: #F6F1E7;
      --ink-2: #BEB5A5;
      --ink-3: #857D6E;
      --accent: #F59E0B;
      --accent-soft: rgba(245, 158, 11, 0.14);
      --ok: #34D399;
      --ok-soft: rgba(52, 211, 153, 0.14);
      --warn: #FBBF24;
      --warn-soft: rgba(251, 191, 36, 0.15);
      --hot: #FB923C;
      --fail: #F87171;
      --fail-soft: rgba(248, 113, 113, 0.14);
      --radius: 16px;
      --shadow: 0 12px 32px rgba(0, 0, 0, 0.35);
    }}
    [data-theme="light"] {{
      --canvas: #F8F5EE;
      --surface: #FFFFFF;
      --surface-2: #F2ECE0;
      --border: #E5DCCB;
      --grid: #EAE2D3;
      --ink: #1C1914;
      --ink-2: #574F43;
      --ink-3: #857B6C;
      --accent: #D97706;
      --accent-soft: rgba(217, 119, 6, 0.12);
      --ok: #059669;
      --ok-soft: rgba(5, 150, 105, 0.12);
      --warn: #D97706;
      --warn-soft: rgba(217, 119, 6, 0.12);
      --hot: #EA580C;
      --fail: #DC2626;
      --fail-soft: rgba(220, 38, 38, 0.10);
      --shadow: 0 8px 24px rgba(28, 25, 20, 0.06);
    }}
    * {{ box-sizing: border-box; }}
    body {{
      margin: 0;
      background: var(--canvas);
      color: var(--ink);
      font-family: -apple-system, BlinkMacSystemFont, "SF Pro Display", "Inter", "Segoe UI", Roboto, sans-serif;
      line-height: 1.5;
      -webkit-font-smoothing: antialiased;
    }}
    .wrap {{
      max-width: 1180px;
      margin: 0 auto;
      padding: 28px 20px 64px;
    }}
    header.hero {{
      display: flex;
      flex-wrap: wrap;
      justify-content: space-between;
      align-items: flex-start;
      gap: 16px;
      margin-bottom: 28px;
      padding-bottom: 24px;
      border-bottom: 1px solid var(--border);
    }}
    .brand {{
      display: flex;
      align-items: center;
      gap: 14px;
    }}
    .sun-mark {{
      width: 46px;
      height: 46px;
      border-radius: 50%;
      background: radial-gradient(circle at 38% 35%, #FDE68A, #F59E0B 58%, #B45309 100%);
      box-shadow: 0 0 28px rgba(245, 158, 11, 0.45);
      flex-shrink: 0;
    }}
    h1 {{
      margin: 0;
      font-size: clamp(1.5rem, 3vw, 2.15rem);
      letter-spacing: -0.02em;
    }}
    .subtitle {{
      margin: 4px 0 0;
      color: var(--ink-2);
      font-size: 0.96rem;
    }}
    .controls {{
      display: flex;
      flex-wrap: wrap;
      align-items: center;
      gap: 8px;
    }}
    .pill {{
      display: inline-flex;
      align-items: center;
      gap: 6px;
      padding: 6px 12px;
      border-radius: 999px;
      background: var(--surface-2);
      border: 1px solid var(--border);
      color: var(--ink-2);
      font-size: 0.8rem;
      font-weight: 600;
    }}
    button.btn {{
      cursor: pointer;
      border: 1px solid var(--border);
      background: var(--surface);
      color: var(--ink);
      padding: 7px 14px;
      border-radius: 999px;
      font-size: 0.83rem;
      font-weight: 600;
      transition: background 0.15s, border-color 0.15s, color 0.15s;
    }}
    button.btn:hover {{ border-color: var(--accent); }}
    button.btn.active {{
      background: var(--accent-soft);
      border-color: var(--accent);
      color: var(--accent);
    }}
    section {{ margin-top: 34px; }}
    .section-head {{
      display: flex;
      flex-wrap: wrap;
      justify-content: space-between;
      align-items: baseline;
      gap: 12px;
      margin-bottom: 14px;
    }}
    h2 {{
      margin: 0;
      font-size: 1.24rem;
      letter-spacing: -0.015em;
    }}
    .section-note {{
      color: var(--ink-3);
      font-size: 0.85rem;
    }}
    .grid-cards {{
      display: grid;
      grid-template-columns: repeat(auto-fit, minmax(265px, 1fr));
      gap: 16px;
    }}
    .card {{
      background: var(--surface);
      border: 1px solid var(--border);
      border-radius: var(--radius);
      padding: 20px;
      box-shadow: var(--shadow);
    }}
    .device-dot {{
      width: 10px;
      height: 10px;
      border-radius: 50%;
      display: inline-block;
      margin-right: 8px;
      flex-shrink: 0;
    }}
    .device-head {{
      display: flex;
      justify-content: space-between;
      align-items: flex-start;
      gap: 8px;
    }}
    .device-title {{
      font-weight: 700;
      font-size: 0.98rem;
      display: flex;
      align-items: center;
    }}
    .device-meta {{
      color: var(--ink-3);
      font-size: 0.81rem;
      margin-top: 4px;
    }}
    .big-score-row {{
      display: flex;
      align-items: baseline;
      justify-content: space-between;
      margin: 14px 0 4px;
      gap: 8px;
    }}
    .big-score {{
      font-size: 2.2rem;
      font-weight: 800;
      letter-spacing: -0.03em;
      font-variant-numeric: tabular-nums;
    }}
    .kpi-grid {{
      display: grid;
      grid-template-columns: repeat(2, 1fr);
      gap: 10px 12px;
      margin-top: 14px;
      padding-top: 14px;
      border-top: 1px solid var(--border);
    }}
    .kpi-label {{
      font-size: 0.72rem;
      color: var(--ink-3);
      text-transform: uppercase;
      letter-spacing: 0.04em;
    }}
    .kpi-val {{
      font-size: 0.94rem;
      font-weight: 700;
      font-variant-numeric: tabular-nums;
      margin-top: 2px;
    }}
    .legend {{
      display: flex;
      flex-wrap: wrap;
      gap: 12px 18px;
      margin-bottom: 12px;
      font-size: 0.84rem;
      color: var(--ink-2);
    }}
    .legend-item {{
      display: inline-flex;
      align-items: center;
      gap: 6px;
    }}
    .svg-box {{
      position: relative;
      width: 100%;
    }}
    .svg-box svg {{
      width: 100%;
      height: auto;
      display: block;
      overflow: visible;
    }}
    .tooltip {{
      position: absolute;
      pointer-events: none;
      background: var(--surface-2);
      border: 1px solid var(--border);
      border-radius: 10px;
      padding: 8px 11px;
      font-size: 0.8rem;
      color: var(--ink);
      box-shadow: var(--shadow);
      z-index: 20;
      display: none;
      min-width: 170px;
      font-variant-numeric: tabular-nums;
    }}
    .ribbon-row {{
      display: grid;
      grid-template-columns: minmax(150px, 220px) 1fr 90px;
      align-items: center;
      gap: 10px;
      margin-top: 10px;
      font-size: 0.82rem;
    }}
    .ribbon-track {{
      display: grid;
      grid-auto-flow: column;
      grid-auto-columns: 1fr;
      gap: 2px;
      height: 14px;
    }}
    .ribbon-cell {{
      border-radius: 3px;
      height: 100%;
    }}
    .energy-strip {{
      display: grid;
      grid-template-columns: repeat(auto-fit, minmax(220px, 1fr));
      gap: 12px;
      margin-top: 16px;
      padding-top: 16px;
      border-top: 1px solid var(--border);
    }}
    .energy-tile {{
      background: var(--surface-2);
      border: 1px solid var(--border);
      border-radius: 12px;
      padding: 12px 14px;
      font-size: 0.83rem;
      font-variant-numeric: tabular-nums;
    }}
    .bar-group {{ margin-bottom: 16px; }}
    .bar-group-title {{
      font-size: 0.92rem;
      font-weight: 600;
      margin-bottom: 6px;
    }}
    .bar-row {{
      display: grid;
      grid-template-columns: minmax(140px, 220px) 1fr 96px;
      align-items: center;
      gap: 10px;
      margin-bottom: 6px;
      font-size: 0.84rem;
    }}
    .bar-device {{
      color: var(--ink-2);
      white-space: nowrap;
      overflow: hidden;
      text-overflow: ellipsis;
    }}
    .bar-track {{
      height: 11px;
      border-radius: 999px;
      background: var(--surface-2);
      overflow: hidden;
    }}
    .bar-fill {{
      height: 100%;
      border-radius: 999px;
      transition: width 0.35s ease;
    }}
    .bar-val {{
      text-align: right;
      font-weight: 700;
      font-variant-numeric: tabular-nums;
    }}
    .table-wrap {{
      overflow-x: auto;
      background: var(--surface);
      border: 1px solid var(--border);
      border-radius: var(--radius);
      box-shadow: var(--shadow);
    }}
    table {{
      width: 100%;
      border-collapse: collapse;
      font-size: 0.87rem;
      font-variant-numeric: tabular-nums;
    }}
    th, td {{
      padding: 11px 14px;
      text-align: left;
      border-bottom: 1px solid var(--border);
    }}
    th {{
      font-size: 0.74rem;
      text-transform: uppercase;
      letter-spacing: 0.04em;
      color: var(--ink-3);
      background: var(--surface-2);
    }}
    tr:last-child td {{ border-bottom: none; }}
    .badge {{
      display: inline-block;
      padding: 2px 8px;
      border-radius: 999px;
      font-size: 0.74rem;
      font-weight: 700;
      white-space: nowrap;
    }}
    .badge-pass {{ background: var(--ok-soft); color: var(--ok); }}
    .badge-warn {{ background: var(--warn-soft); color: var(--warn); }}
    .badge-fail {{ background: var(--fail-soft); color: var(--fail); }}
    .badge-muted {{ background: var(--surface-2); color: var(--ink-3); }}
    details.case-matrix {{ margin-top: 14px; }}
    details.case-matrix summary {{
      cursor: pointer;
      font-weight: 600;
      color: var(--accent);
      padding: 8px 0;
    }}
    .links-grid {{
      display: flex;
      flex-wrap: wrap;
      gap: 10px;
      margin-top: 12px;
    }}
    a.dl-link {{
      color: var(--ink);
      text-decoration: none;
      padding: 8px 14px;
      border-radius: 10px;
      background: var(--surface-2);
      border: 1px solid var(--border);
      font-size: 0.83rem;
      font-weight: 600;
    }}
    a.dl-link:hover {{ border-color: var(--accent); color: var(--accent); }}
    footer {{
      margin-top: 48px;
      padding-top: 20px;
      border-top: 1px solid var(--border);
      color: var(--ink-3);
      font-size: 0.82rem;
      display: flex;
      flex-wrap: wrap;
      justify-content: space-between;
      gap: 12px;
    }}
    @media (max-width: 640px) {{
      .bar-row {{ grid-template-columns: 112px 1fr 78px; }}
      .ribbon-row {{ grid-template-columns: 112px 1fr 74px; }}
    }}
  </style>
</head>
<body>
  <div class="wrap">
    <header class="hero">
      <div class="brand">
        <div class="sun-mark" aria-hidden="true"></div>
        <div>
          <h1>Salk On-Device AI Benchmarks</h1>
          <p class="subtitle">100% private, offline inference &amp; sustained thermal telemetry — Salk Eval Suite v{suite_ver} across {device_count} devices.</p>
        </div>
      </div>
      <div class="controls">
        <span class="pill">Zero Cloud · Zero Telemetry</span>
        <button id="exportCsvBtn" class="btn" type="button">Export CSV</button>
        <button id="themeToggle" class="btn" type="button">Light theme</button>
      </div>
    </header>

    <section aria-label="Device overview">
      <div class="section-head">
        <h2>Executive Device Comparison</h2>
        <span class="section-note">28 deterministic offline cases · Cool vs. sustained throughput · Thermal &amp; energy telemetry</span>
      </div>
      <div id="deviceCards" class="grid-cards"></div>
    </section>

    <section aria-label="Thermal throttling curve">
      <div class="section-head">
        <h2>Sustained Speed &amp; Thermal Throttling Curve (Cases 1 → 28)</h2>
        <span class="section-note">Hover points for exact case speed, temperature &amp; thermal state</span>
      </div>
      <div class="card">
        <div id="throttleLegend" class="legend"></div>
        <div class="svg-box" id="throttleChartBox">
          <div class="tooltip" id="throttleTooltip"></div>
        </div>
      </div>
    </section>

    <section aria-label="Temperature power and thermal timeline">
      <div class="section-head">
        <h2>Temperature, Power &amp; Thermal State Timeline</h2>
        <div class="controls" id="thermalMetricButtons">
          <button class="btn active" data-metric="batteryTempC" type="button">Battery Temp (°C)</button>
          <button class="btn" data-metric="powerWatts" type="button">Discharge Power (W)</button>
        </div>
      </div>
      <div class="card">
        <div id="thermalSensorChartBox" class="svg-box">
          <div class="tooltip" id="thermalTooltip"></div>
        </div>
        <div id="thermalRibbons" style="margin-top: 14px;"></div>
        <div id="energyStrip" class="energy-strip"></div>
      </div>
    </section>

    <section aria-label="Eval Suite quality">
      <div class="section-head">
        <h2>Salk Eval Suite v{suite_ver} — 5-Category Quality</h2>
        <span class="section-note">Tool Precision · RAG Grounding · Personal Memory · Reasoning &amp; Honesty · Voice Readiness</span>
      </div>
      <div class="card">
        <div id="categoryBars"></div>
        <details class="case-matrix">
          <summary>Inspect all 28 per-case results side by side</summary>
          <div class="table-wrap" style="margin-top: 10px;">
            <table id="caseMatrixTable"></table>
          </div>
        </details>
      </div>
    </section>

    <section aria-label="Chat model speeds">
      <div class="section-head">
        <h2>All Chat Models Speed Comparison (Qwen 3.5 Family)</h2>
        <div class="controls" id="speedMetricButtons">
          <button class="btn active" data-metric="decodeTokPerSec" type="button">Decode (tok/s)</button>
          <button class="btn" data-metric="prefillTokPerSec" type="button">Prefill (tok/s)</button>
          <button class="btn" data-metric="ttftMs" type="button">TTFT (ms)</button>
        </div>
      </div>
      <div class="card" id="modelSpeedsContainer"></div>
    </section>

    <section aria-label="Audio benchmark">
      <div class="section-head">
        <h2>On-Device Voice Stack (Supertonic 3 TTS &amp; Parakeet STT)</h2>
        <span class="section-note">100% local speech synthesis and speech recognition in Airplane Mode</span>
      </div>
      <div class="table-wrap">
        <table id="audioTable"></table>
      </div>
    </section>

    <section aria-label="Memory KV Cache and SSD">
      <div class="section-head">
        <h2>Memory, KV Cache, Extended SSD &amp; Auto-Calibrated Budgets</h2>
        <span class="section-note">Calibrated automatically during Onboarding Phone Check via shared KMP logic</span>
      </div>
      <div class="table-wrap">
        <table id="memoryTable"></table>
      </div>
    </section>

    <section aria-label="Methodology and raw reports">
      <div class="section-head">
        <h2>Reproducible Methodology &amp; Raw Reports</h2>
        <span class="section-note">All reports strip device serials, usernames, and local paths</span>
      </div>
      <div class="card">
        <p style="margin-top: 0; color: var(--ink-2);">
          Every device executes the exact same 28 deterministic cases from <strong>Salk Eval Suite v{suite_ver}</strong>
          using Salk's lean production system prompts and isolated synthetic Knowledge Packs, Personal Memory, and
          offline web-search fixtures. Battery temperature (°C) and instantaneous discharge power (W) are sampled
          directly from hardware sensors where exposed by the OS; on iOS, OS thermal pressure states
          (<code>NOMINAL</code> → <code>FAIR</code> → <code>SERIOUS</code> → <code>CRITICAL</code>) and battery Δ%
          are reported transparently. Re-generate this page anytime via
          <code>python3 evals/build-comparison-site.py</code>.
        </p>
        <div id="rawLinks" class="links-grid"></div>
      </div>
    </section>

    <footer>
      <span>Generated {html.escape(generated_utc)} · Salk Open-Source Benchmark Suite</span>
      <span>Apache License 2.0 · 100% Local Inference</span>
    </footer>
  </div>

  <script id="benchmarkData" type="application/json">{embedded_json}</script>
  <script>
    (function () {{
      const data = JSON.parse(document.getElementById("benchmarkData").textContent);
      const devices = data.devices || [];

      const root = document.documentElement;
      const themeBtn = document.getElementById("themeToggle");
      const savedTheme = localStorage.getItem("salk_bench_theme");
      if (savedTheme === "light" || savedTheme === "dark") {{
        root.setAttribute("data-theme", savedTheme);
      }}
      function syncThemeLabel() {{
        const isDark = root.getAttribute("data-theme") !== "light";
        themeBtn.textContent = isDark ? "Light theme" : "Dark theme";
      }}
      syncThemeLabel();
      themeBtn.addEventListener("click", () => {{
        const next = root.getAttribute("data-theme") === "light" ? "dark" : "light";
        root.setAttribute("data-theme", next);
        localStorage.setItem("salk_bench_theme", next);
        syncThemeLabel();
      }});

      function esc(str) {{
        return String(str ?? "")
          .replace(/&/g, "&amp;")
          .replace(/</g, "&lt;")
          .replace(/>/g, "&gt;")
          .replace(/"/g, "&quot;");
      }}
      function fmt1(v) {{
        const n = Number(v);
        return Number.isFinite(n) ? n.toFixed(1) : "—";
      }}
      function thermalColor(state) {{
        const s = String(state || "").toUpperCase();
        if (s === "NONE" || s === "NOMINAL") return "#10B981";
        if (s === "LIGHT" || s === "FAIR") return "#F59E0B";
        if (s === "MODERATE" || s === "SERIOUS") return "#F97316";
        if (s === "SEVERE" || s === "CRITICAL" || s === "EMERGENCY") return "#EF4444";
        return "#6B7280";
      }}
      function powerBadge(th) {{
        if (th.isCharging === true) return `<span class="badge badge-warn">USB Power</span>`;
        if (th.isCharging === false) return `<span class="badge badge-pass">Battery</span>`;
        return `<span class="badge badge-muted">v1.0</span>`;
      }}

      // 1. Executive Device Hero Cards
      const cardsEl = document.getElementById("deviceCards");
      cardsEl.innerHTML = devices.map(d => {{
        const env = d.environment;
        const sp = d.speed;
        const th = d.thermalEnergy || {{}};
        const cool = th.coolDecodeTokPerSec != null ? fmt1(th.coolDecodeTokPerSec) : fmt1(sp.avgDecodeTokPerSec);
        const sust = th.sustainedDecodeTokPerSec != null ? fmt1(th.sustainedDecodeTokPerSec) : fmt1(sp.avgDecodeTokPerSec);
        const ret = th.thermalRetentionPercent != null ? `${{fmt1(th.thermalRetentionPercent)}}%` : "—";
        const thermalReadout = th.batteryTempPeakC != null
          ? `${{fmt1(th.batteryTempPeakC)}}°C peak${{th.batteryTempDeltaC != null ? ` (+${{fmt1(th.batteryTempDeltaC)}}°C)` : ""}}`
          : (th.thermalStatePeak ? `${{esc(th.thermalStatePeak)}} peak` : "—");
        const energyReadout = th.avgPowerWatts != null
          ? `${{fmt1(th.avgPowerWatts)}} W${{th.mwhPerThousandTokens != null ? ` · ${{fmt1(th.mwhPerThousandTokens)}} mWh/1K` : ""}}`
          : (th.batteryDeltaPercent != null ? `Battery Δ ${{th.batteryDeltaPercent}}%` : "—");
        return `
          <article class="card">
            <div class="device-head">
              <div class="device-title">
                <span class="device-dot" style="background:${{d.color}}"></span>
                ${{esc(d.label)}}
              </div>
              ${{powerBadge(th)}}
            </div>
            <div class="device-meta">
              ${{esc(env.modelDisplayName)}} (${{esc(env.quantization)}}) · ${{esc(env.osVersionLabel)}} · ${{env.ramTierGb}} GB RAM
            </div>
            <div class="big-score-row">
              <div class="big-score">${{fmt1(d.overallScorePercent)}}%</div>
              <div class="device-meta">${{d.passedCases}} / ${{d.totalCases}} passed · ${{env.contextTokens}} ctx</div>
            </div>
            <div class="kpi-grid">
              <div>
                <div class="kpi-label">Cool → Sustained</div>
                <div class="kpi-val">${{cool}} → ${{sust}} t/s</div>
              </div>
              <div>
                <div class="kpi-label">Thermal Retention</div>
                <div class="kpi-val">${{ret}}</div>
              </div>
              <div>
                <div class="kpi-label">Peak Temp / State</div>
                <div class="kpi-val">${{thermalReadout}}</div>
              </div>
              <div>
                <div class="kpi-label">Power / Battery</div>
                <div class="kpi-val">${{energyReadout}}</div>
              </div>
            </div>
          </article>
        `;
      }}).join("");

      // 2. Interactive SVG Chart #1 — Thermal Throttling Curve (Decode tok/s across Cases 1..28)
      function renderThrottleChart() {{
        const legendEl = document.getElementById("throttleLegend");
        legendEl.innerHTML = devices.map(d => {{
          const th = d.thermalEnergy || {{}};
          const badge = th.thermalRetentionPercent != null
            ? ` <span class="badge ${{th.thermalRetentionPercent >= 80 ? "badge-pass" : "badge-warn"}}">${{fmt1(th.thermalRetentionPercent)}}% retained</span>`
            : "";
          return `<span class="legend-item"><span class="device-dot" style="background:${{d.color}};margin:0"></span><strong>${{esc(d.label)}}</strong>${{badge}}</span>`;
        }}).join("");

        const W = 960, H = 290, padL = 52, padR = 24, padT = 18, padB = 38;
        const plotW = W - padL - padR, plotH = H - padT - padB;
        let maxY = 10, maxX = 28;
        devices.forEach(d => {{
          const samples = (d.thermalEnergy && d.thermalEnergy.samples) || [];
          if (samples.length > maxX) maxX = samples.length;
          samples.forEach(s => {{ if (Number(s.decodeTokPerSec || 0) > maxY) maxY = Number(s.decodeTokPerSec); }});
        }});
        maxY = Math.ceil(maxY / 5) * 5;

        const xAt = idx => padL + ((idx - 1) / Math.max(1, maxX - 1)) * plotW;
        const yAt = val => padT + plotH - (Math.max(0, val) / maxY) * plotH;

        let svg = `<svg viewBox="0 0 ${{W}} ${{H}}" role="img" aria-label="Decode speed across 28 cases">`;
        for (let i = 0; i <= 4; i++) {{
          const val = (maxY / 4) * i;
          const y = yAt(val);
          svg += `<line x1="${{padL}}" y1="${{y}}" x2="${{W - padR}}" y2="${{y}}" stroke="var(--grid)" stroke-width="1" />`;
          svg += `<text x="${{padL - 8}}" y="${{y + 4}}" text-anchor="end" fill="var(--ink-3)" font-size="11">${{val.toFixed(0)}}</text>`;
        }}
        [1, 7, 14, 21, maxX].forEach(c => {{
          const x = xAt(c);
          svg += `<text x="${{x}}" y="${{H - 12}}" text-anchor="middle" fill="var(--ink-3)" font-size="11">Case ${{c}}</text>`;
        }});
        svg += `<text x="14" y="${{padT + plotH / 2}}" transform="rotate(-90 14 ${{padT + plotH / 2}})" text-anchor="middle" fill="var(--ink-3)" font-size="11">Decode (tok/s)</text>`;

        devices.forEach((d, di) => {{
          const samples = ((d.thermalEnergy && d.thermalEnergy.samples) || []).filter(s => Number(s.decodeTokPerSec || 0) > 0);
          if (samples.length === 0) return;
          const pts = samples.map(s => `${{xAt(s.caseIndex).toFixed(1)}},${{yAt(s.decodeTokPerSec).toFixed(1)}}`).join(" ");
          svg += `<polyline fill="none" stroke="${{d.color}}" stroke-width="2.6" stroke-linejoin="round" stroke-linecap="round" points="${{pts}}" />`;
          samples.forEach(s => {{
            const cx = xAt(s.caseIndex).toFixed(1);
            const cy = yAt(s.decodeTokPerSec).toFixed(1);
            svg += `<circle class="pt-throttle" data-dev="${{di}}" data-case="${{s.caseIndex}}" cx="${{cx}}" cy="${{cy}}" r="4" fill="${{d.color}}" stroke="var(--surface)" stroke-width="1.5" style="cursor:pointer" />`;
          }});
        }});
        svg += `</svg>`;

        const box = document.getElementById("throttleChartBox");
        const tip = document.getElementById("throttleTooltip");
        box.innerHTML = svg;
        box.appendChild(tip);

        box.querySelectorAll(".pt-throttle").forEach(el => {{
          el.addEventListener("mouseenter", ev => {{
            const dev = devices[Number(el.getAttribute("data-dev"))];
            const cIdx = Number(el.getAttribute("data-case"));
            const s = (dev.thermalEnergy.samples || []).find(x => x.caseIndex === cIdx);
            if (!s) return;
            const extra = [
              s.batteryTempC != null ? `Temp: ${{fmt1(s.batteryTempC)}}°C` : null,
              s.powerWatts != null ? `Power: ${{fmt1(s.powerWatts)}} W` : null,
              s.thermalState ? `Thermal: ${{esc(s.thermalState)}}` : null,
              s.batteryPercent != null ? `Battery: ${{s.batteryPercent}}%` : null,
            ].filter(Boolean).join("<br/>");
            tip.innerHTML = `<strong>${{esc(dev.label)}}</strong><br/>Case #${{s.caseIndex}} (<code>${{esc(s.caseId)}}</code>)<br/>Decode: <strong>${{fmt1(s.decodeTokPerSec)}} tok/s</strong> · TTFT ${{fmt1(s.ttftMs)}} ms${{extra ? "<br/>" + extra : ""}}`;
            const rect = box.getBoundingClientRect();
            const px = Math.min(rect.width - 190, Math.max(8, ev.clientX - rect.left + 12));
            const py = Math.max(8, ev.clientY - rect.top - 52);
            tip.style.left = px + "px";
            tip.style.top = py + "px";
            tip.style.display = "block";
          }});
          el.addEventListener("mouseleave", () => {{ tip.style.display = "none"; }});
        }});
      }}
      renderThrottleChart();

      // 3. Interactive SVG Chart #2 — Battery Temp (°C) / Power (W) + Thermal State Ribbons + Energy Strip
      function renderThermalChart(metric) {{
        const box = document.getElementById("thermalSensorChartBox");
        const tip = document.getElementById("thermalTooltip");
        const hasAny = devices.some(d => ((d.thermalEnergy && d.thermalEnergy.samples) || []).some(s => s[metric] != null));
        if (!hasAny) {{
          const label = metric === "batteryTempC" ? "battery temperature (°C)" : "discharge power (W)";
          box.innerHTML = `<div style="padding:14px;border-radius:12px;background:var(--surface-2);color:var(--ink-3);font-size:0.86rem;">No hardware ${{label}} samples recorded in these baselines yet (populates automatically on Android schema v1.2 baselines; iOS thermal pressure ribbons appear below).</div>`;
          box.appendChild(tip);
          return;
        }}

        const W = 960, H = 220, padL = 52, padR = 24, padT = 16, padB = 34;
        const plotW = W - padL - padR, plotH = H - padT - padB;
        let minY = Infinity, maxY = -Infinity, maxX = 28;
        devices.forEach(d => {{
          const samples = (d.thermalEnergy && d.thermalEnergy.samples) || [];
          if (samples.length > maxX) maxX = samples.length;
          samples.forEach(s => {{
            if (s[metric] != null) {{
              const v = Number(s[metric]);
              if (v < minY) minY = v;
              if (v > maxY) maxY = v;
            }}
          }});
        }});
        minY = metric === "batteryTempC" ? Math.floor(Math.max(0, minY - 2)) : 0;
        maxY = Math.ceil(maxY + (metric === "batteryTempC" ? 2 : 1));
        const spanY = Math.max(1, maxY - minY);
        const unit = metric === "batteryTempC" ? "°C" : "W";

        const xAt = idx => padL + ((idx - 1) / Math.max(1, maxX - 1)) * plotW;
        const yAt = val => padT + plotH - ((val - minY) / spanY) * plotH;

        let svg = `<svg viewBox="0 0 ${{W}} ${{H}}" role="img" aria-label="Thermal and power timeline">`;
        for (let i = 0; i <= 4; i++) {{
          const val = minY + (spanY / 4) * i;
          const y = yAt(val);
          svg += `<line x1="${{padL}}" y1="${{y}}" x2="${{W - padR}}" y2="${{y}}" stroke="var(--grid)" stroke-width="1" />`;
          svg += `<text x="${{padL - 8}}" y="${{y + 4}}" text-anchor="end" fill="var(--ink-3)" font-size="11">${{val.toFixed(1)}}${{unit}}</text>`;
        }}
        [1, 7, 14, 21, maxX].forEach(c => {{
          svg += `<text x="${{xAt(c)}}" y="${{H - 10}}" text-anchor="middle" fill="var(--ink-3)" font-size="11">Case ${{c}}</text>`;
        }});

        devices.forEach((d, di) => {{
          const samples = ((d.thermalEnergy && d.thermalEnergy.samples) || []).filter(s => s[metric] != null);
          if (samples.length === 0) return;
          const pts = samples.map(s => `${{xAt(s.caseIndex).toFixed(1)}},${{yAt(Number(s[metric])).toFixed(1)}}`).join(" ");
          svg += `<polyline fill="none" stroke="${{d.color}}" stroke-width="2.5" points="${{pts}}" />`;
          samples.forEach(s => {{
            svg += `<circle class="pt-therm" data-dev="${{di}}" data-case="${{s.caseIndex}}" cx="${{xAt(s.caseIndex).toFixed(1)}}" cy="${{yAt(Number(s[metric])).toFixed(1)}}" r="3.8" fill="${{d.color}}" stroke="var(--surface)" stroke-width="1.4" style="cursor:pointer" />`;
          }});
        }});
        svg += `</svg>`;
        box.innerHTML = svg;
        box.appendChild(tip);

        box.querySelectorAll(".pt-therm").forEach(el => {{
          el.addEventListener("mouseenter", ev => {{
            const dev = devices[Number(el.getAttribute("data-dev"))];
            const cIdx = Number(el.getAttribute("data-case"));
            const s = (dev.thermalEnergy.samples || []).find(x => x.caseIndex === cIdx);
            if (!s) return;
            tip.innerHTML = `<strong>${{esc(dev.label)}}</strong><br/>Case #${{s.caseIndex}} (${{fmt1(s.elapsedSec)}}s)<br/>${{metric === "batteryTempC" ? "Battery Temp" : "Power"}}: <strong>${{fmt1(s[metric])}} ${{unit}}</strong>`;
            const rect = box.getBoundingClientRect();
            tip.style.left = Math.min(rect.width - 180, Math.max(8, ev.clientX - rect.left + 12)) + "px";
            tip.style.top = Math.max(8, ev.clientY - rect.top - 48) + "px";
            tip.style.display = "block";
          }});
          el.addEventListener("mouseleave", () => {{ tip.style.display = "none"; }});
        }});
      }}

      renderThermalChart("batteryTempC");
      document.querySelectorAll("#thermalMetricButtons button").forEach(btn => {{
        btn.addEventListener("click", () => {{
          document.querySelectorAll("#thermalMetricButtons button").forEach(b => b.classList.remove("active"));
          btn.classList.add("active");
          renderThermalChart(btn.getAttribute("data-metric"));
        }});
      }});

      // Thermal state color ribbons (Nominal -> Fair -> Serious -> Critical)
      const ribbonsEl = document.getElementById("thermalRibbons");
      ribbonsEl.innerHTML = `<div class="section-note" style="margin-bottom:6px;">Per-case OS Thermal State Ribbon (Cases 1 → 28 · Green = Nominal, Amber = Fair/Light, Orange = Moderate/Serious, Red = Severe/Critical)</div>` +
        devices.map(d => {{
          const th = d.thermalEnergy || {{}};
          const samples = th.samples || [];
          const cells = samples.map(s => {{
            const col = thermalColor(s.thermalState);
            const label = s.thermalState || "Not sampled (v1.0)";
            return `<div class="ribbon-cell" style="background:${{col}}" title="Case #${{s.caseIndex}}: ${{esc(label)}}"></div>`;
          }}).join("");
          return `
            <div class="ribbon-row">
              <div class="bar-device">${{esc(d.label)}}</div>
              <div class="ribbon-track">${{cells}}</div>
              <div class="bar-val" style="font-size:0.76rem">${{esc(th.thermalStatePeak || "—")}}</div>
            </div>
          `;
        }}).join("");

      // Energy efficiency strip
      const energyEl = document.getElementById("energyStrip");
      energyEl.innerHTML = devices.map(d => {{
        const th = d.thermalEnergy || {{}};
        return `
          <div class="energy-tile">
            <div style="display:flex;justify-content:space-between;align-items:center;gap:6px;margin-bottom:6px;">
              <strong><span class="device-dot" style="background:${{d.color}}"></span>${{esc(d.label)}}</strong>
              ${{powerBadge(th)}}
            </div>
            <div>Battery: <strong>${{th.batteryStartPercent != null ? `${{th.batteryStartPercent}}% → ${{th.batteryEndPercent}}% (Δ ${{th.batteryDeltaPercent}}%)` : "—"}}</strong></div>
            <div>Power: <strong>${{th.avgPowerWatts != null ? `${{fmt1(th.avgPowerWatts)}} W avg / ${{fmt1(th.peakPowerWatts)}} W peak` : "OS-restricted / USB"}}</strong></div>
            <div>Efficiency: <strong>${{th.tokensPerWh != null ? `${{fmt1(th.tokensPerWh)}} tok/Wh · ${{fmt1(th.mwhPerThousandTokens)}} mWh/1K` : "—"}}</strong></div>
          </div>
        `;
      }}).join("");

      // 4. Category Grouped Bars + 28-Case Matrix
      const catEl = document.getElementById("categoryBars");
      catEl.innerHTML = data.categories.map(cat => {{
        const rows = devices.map(d => {{
          const c = d.categories[cat.id] || {{ passed: 0, total: 0, scorePercent: 0 }};
          const pct = Math.max(0, Math.min(100, Number(c.scorePercent || 0)));
          return `
            <div class="bar-row">
              <div class="bar-device" title="${{esc(d.label)}}">${{esc(d.label)}}</div>
              <div class="bar-track"><div class="bar-fill" style="width:${{pct}}%;background:${{d.color}}"></div></div>
              <div class="bar-val">${{fmt1(pct)}}% (${{c.passed}}/${{c.total}})</div>
            </div>
          `;
        }}).join("");
        return `<div class="bar-group"><div class="bar-group-title">${{esc(cat.name)}}</div>${{rows}}</div>`;
      }}).join("");

      const caseTable = document.getElementById("caseMatrixTable");
      const caseHead = `<thead><tr><th>Case</th><th>Category</th>${{devices.map(d => `<th>${{esc(d.label)}}</th>`).join("")}}</tr></thead>`;
      const caseBody = `<tbody>${{data.orderedCases.map(oc => {{
        const cells = devices.map(d => {{
          const res = d.cases[oc.caseId];
          if (!res) return `<td><span class="badge badge-muted">—</span></td>`;
          const cls = res.passed ? "badge-pass" : "badge-fail";
          const lbl = res.passed ? "PASS" : "FAIL";
          const tip = res.passed
            ? `${{fmt1(res.decodeTokPerSec)}} tok/s · TTFT ${{fmt1(res.ttftMs)}} ms`
            : (res.failureReasons || []).join("; ");
          return `<td title="${{esc(tip)}}"><span class="badge ${{cls}}">${{lbl}}</span> <span style="color:var(--ink-3);font-size:0.78rem">${{fmt1(res.decodeTokPerSec)}} t/s</span></td>`;
        }}).join("");
        return `<tr><td><code>${{esc(oc.caseId)}}</code><div style="color:var(--ink-3);font-size:0.78rem">${{esc(oc.title)}}</div></td><td>${{esc(oc.category)}}</td>${{cells}}</tr>`;
      }}).join("")}}</tbody>`;
      caseTable.innerHTML = caseHead + caseBody;

      // 5. All Chat Models Speed Comparison
      function collectModels() {{
        const map = new Map();
        devices.forEach(d => {{
          const list = (d.companionBenchmarks && d.companionBenchmarks.modelSpeeds) || [];
          if (list.length > 0) {{
            list.forEach(m => {{
              const key = m.displayName || m.modelDisplayName || m.modelId;
              if (!map.has(key)) map.set(key, {{}});
              map.get(key)[d.id] = m;
            }});
          }} else {{
            const key = `${{d.environment.modelDisplayName || "Qwen 3.5 4B"}} (Eval Avg)`;
            if (!map.has(key)) map.set(key, {{}});
            map.get(key)[d.id] = {{
              decodeTokPerSec: d.speed.avgDecodeTokPerSec,
              prefillTokPerSec: d.speed.avgPrefillTokPerSec,
              ttftMs: d.speed.avgTtftMs,
              modelLoadMs: d.speed.modelLoadMs,
            }};
          }}
        }});
        return map;
      }}
      const modelMap = collectModels();
      function renderModelSpeeds(metric) {{
        const container = document.getElementById("modelSpeedsContainer");
        let maxVal = 1;
        modelMap.forEach(perDev => {{
          Object.values(perDev).forEach(m => {{
            const v = Number(m[metric] || 0);
            if (v > maxVal) maxVal = v;
          }});
        }});
        const unit = metric === "ttftMs" ? "ms" : "tok/s";
        const htmlBlocks = [];
        modelMap.forEach((perDev, modelName) => {{
          const rows = devices.map(d => {{
            const m = perDev[d.id];
            if (!m) {{
              return `<div class="bar-row"><div class="bar-device">${{esc(d.label)}}</div><div class="bar-track"></div><div class="bar-val" style="color:var(--ink-3)">—</div></div>`;
            }}
            const val = Number(m[metric] || 0);
            const pct = Math.max(2, Math.min(100, (val / maxVal) * 100));
            return `
              <div class="bar-row">
                <div class="bar-device">${{esc(d.label)}}</div>
                <div class="bar-track"><div class="bar-fill" style="width:${{pct}}%;background:${{d.color}}"></div></div>
                <div class="bar-val">${{fmt1(val)}} ${{unit}}</div>
              </div>
            `;
          }}).join("");
          htmlBlocks.push(`<div class="bar-group"><div class="bar-group-title">${{esc(modelName)}}</div>${{rows}}</div>`);
        }});
        container.innerHTML = htmlBlocks.join("") || `<p style="color:var(--ink-3);margin:0;">No model speed data found.</p>`;
      }}
      renderModelSpeeds("decodeTokPerSec");
      document.querySelectorAll("#speedMetricButtons button").forEach(btn => {{
        btn.addEventListener("click", () => {{
          document.querySelectorAll("#speedMetricButtons button").forEach(b => b.classList.remove("active"));
          btn.classList.add("active");
          renderModelSpeeds(btn.getAttribute("data-metric"));
        }});
      }});

      // 6. Audio Table
      const audioTable = document.getElementById("audioTable");
      const audioRows = [];
      devices.forEach(d => {{
        const tts = (d.companionBenchmarks && d.companionBenchmarks.ttsSpeeds) || [];
        const stt = (d.companionBenchmarks && d.companionBenchmarks.sttSpeeds) || [];
        tts.forEach(item => {{
          audioRows.push(`<tr><td><span class="device-dot" style="background:${{d.color}}"></span>${{esc(d.label)}}</td><td><span class="badge badge-pass">TTS</span></td><td>${{esc(item.displayName || item.label || "Supertonic 3")}}</td><td>${{fmt1(item.latencyMs)}} ms</td><td>${{item.realtimeFactor ? fmt1(item.realtimeFactor) + "× real-time" : "—"}}</td><td>${{esc(item.notes || "")}}</td></tr>`);
        }});
        stt.forEach(item => {{
          audioRows.push(`<tr><td><span class="device-dot" style="background:${{d.color}}"></span>${{esc(d.label)}}</td><td><span class="badge badge-pass">STT</span></td><td>${{esc(item.displayName || item.label || "Parakeet 250M")}}</td><td>${{fmt1(item.latencyMs)}} ms</td><td>${{item.realtimeFactor ? fmt1(item.realtimeFactor) + "× real-time" : "—"}}</td><td>${{esc(item.notes || "")}}</td></tr>`);
        }});
      }});
      audioTable.innerHTML = `<thead><tr><th>Device</th><th>Role</th><th>Model / Preset</th><th>Latency</th><th>Throughput</th><th>Notes</th></tr></thead><tbody>${{audioRows.length > 0 ? audioRows.join("") : `<tr><td colspan="6" style="color:var(--ink-3)">Companion audio benchmarks populate automatically on schemaVersion 1.1/1.2 baselines.</td></tr>`}}</tbody>`;

      // 7. Memory / KV / SSD / Budgets Table
      const memTable = document.getElementById("memoryTable");
      memTable.innerHTML = `<thead><tr><th>Device</th><th>RAM Tier</th><th>Backend</th><th>Active KV Format</th><th>Extended SSD</th><th>Max Verified Ctx</th><th>Auto Reasoning / Reply</th></tr></thead><tbody>${{
        devices.map(d => {{
          const env = d.environment;
          const kv = env.kvCacheFormat || "Auto";
          const ssd = env.diskAssistedContextVerified === true
            ? `<span class="badge badge-pass">Verified</span>`
            : env.diskAssistedContextVerified === false
              ? `<span class="badge badge-muted">RAM-only</span>`
              : `<span class="badge badge-muted">Pending v1.2</span>`;
          const maxCtx = env.maxVerifiedContextTokens
            ? `${{env.maxVerifiedContextTokens.toLocaleString()}} tok`
            : `${{(env.contextTokens || 0).toLocaleString()}} tok`;
          const budgets = (env.calibratedReasoningBudget && env.calibratedMaxTokens)
            ? `${{env.calibratedReasoningBudget}} / ${{env.calibratedMaxTokens}} tok`
            : "Pending v1.2";
          return `<tr><td><span class="device-dot" style="background:${{d.color}}"></span>${{esc(d.label)}}</td><td>${{env.ramTierGb}} GB</td><td>${{esc(env.backendDevice)}}</td><td><code>${{esc(kv)}}</code></td><td>${{ssd}}</td><td>${{maxCtx}}</td><td>${{budgets}}</td></tr>`;
        }}).join("")
      }}</tbody>`;

      // 8. Raw JSON links + CSV Export
      const rawEl = document.getElementById("rawLinks");
      rawEl.innerHTML = devices.map(d => {{
        let out = `<a class="dl-link" href="../results/${{esc(d.fileName)}}">${{esc(d.fileName)}}</a>`;
        if (d.markdownFileName) {{
          out += `<a class="dl-link" href="../results/${{esc(d.markdownFileName)}}">${{esc(d.markdownFileName)}}</a>`;
        }}
        return out;
      }}).join("");

      document.getElementById("exportCsvBtn").addEventListener("click", () => {{
        const cols = [
          "Device", "Platform", "OS", "RAM_GB", "Backend", "Model", "Context",
          "Overall_Score_Pct", "Passed", "Total", "Avg_Decode_TPS", "Cool_Decode_TPS",
          "Sustained_Decode_TPS", "Thermal_Retention_Pct", "Avg_Prefill_TPS", "Avg_TTFT_Ms",
          "Model_Load_Ms", "Peak_Temp_C", "Thermal_State_Peak", "Avg_Power_W",
          "Tokens_Per_Wh", "mWh_Per_1K_Tok", "Battery_Delta_Pct", "Is_Charging"
        ];
        const rows = [cols.join(",")];
        devices.forEach(d => {{
          const e = d.environment, s = d.speed, t = d.thermalEnergy || {{}};
          const vals = [
            d.label, e.platform, e.osVersionLabel, e.ramTierGb, e.backendDevice,
            e.modelDisplayName, e.contextTokens, d.overallScorePercent, d.passedCases,
            d.totalCases, s.avgDecodeTokPerSec, t.coolDecodeTokPerSec ?? "",
            t.sustainedDecodeTokPerSec ?? "", t.thermalRetentionPercent ?? "",
            s.avgPrefillTokPerSec, s.avgTtftMs, s.modelLoadMs,
            t.batteryTempPeakC ?? "", t.thermalStatePeak ?? "", t.avgPowerWatts ?? "",
            t.tokensPerWh ?? "", t.mwhPerThousandTokens ?? "", t.batteryDeltaPercent ?? "",
            t.isCharging ?? ""
          ].map(v => `"${{String(v).replace(/"/g, '""')}}"`);
          rows.push(vals.join(","));
        }});
        const blob = new Blob([rows.join("\\n") + "\\n"], {{ type: "text/csv;charset=utf-8;" }});
        const url = URL.createObjectURL(blob);
        const a = document.createElement("a");
        a.href = url;
        a.download = "salk-benchmarks-comparison.csv";
        document.body.appendChild(a);
        a.click();
        document.body.removeChild(a);
        URL.revokeObjectURL(url);
      }});
    }})();
  </script>
</body>
</html>
"""


def main() -> int:
    parser = argparse.ArgumentParser(description="Build Salk multi-device benchmark comparison HTML.")
    repo_root = Path(__file__).resolve().parent.parent
    parser.add_argument(
        "--results-dir",
        type=Path,
        default=repo_root / "evals" / "results",
        help="Directory containing baseline-*.json files",
    )
    parser.add_argument(
        "--output",
        type=Path,
        default=repo_root / "evals" / "website" / "index.html",
        help="Output HTML path",
    )
    args = parser.parse_args()

    baselines = load_baselines(args.results_dir)
    if not baselines:
        print(f"Error: no baseline-*.json files found in {args.results_dir}", file=sys.stderr)
        return 1

    generated_utc = datetime.now(timezone.utc).strftime("%Y-%m-%d %H:%M UTC")
    html_text = build_html(baselines, generated_utc)
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(html_text, encoding="utf-8")
    print(f"Generated {args.output} from {len(baselines)} baseline(s): {[b['fileName'] for b in baselines]}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
