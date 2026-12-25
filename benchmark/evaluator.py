#!/usr/bin/env python3
"""Offline evaluator for NeuroFusion benchmark. Never runs model-generated code."""
import argparse
import hashlib
import json
import math
import re
import statistics
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent
GROUPS = {"ru", "logic", "code"}
THERMAL = {"none": 0, "light": 1, "moderate": 2, "severe": 3,
           "critical": 4, "emergency": 5, "shutdown": 6}
SCHEMA = 1

def reject_constant(value):
    raise ValueError("Non-finite JSON number: " + value)

def unique_object(pairs):
    out = {}
    for key, value in pairs:
        if key in out:
            raise ValueError("Duplicate JSON key: " + key)
        out[key] = value
    return out

def parse_json(text):
    return json.loads(text, parse_constant=reject_constant,
                      object_pairs_hook=unique_object)

def equivalent(a, b):
    # JSON booleans are distinct from numbers; preserve array order and exact keys.
    if type(a) is not type(b):
        return False
    if isinstance(a, list):
        return len(a) == len(b) and all(equivalent(x,y) for x,y in zip(a,b))
    if isinstance(a, dict):
        return a.keys() == b.keys() and all(equivalent(a[k],b[k]) for k in a)
    return a == b

def load_cases(text):
    data = parse_json(text)
    if not isinstance(data, dict) or data.get("schema_version") != SCHEMA:
        raise ValueError("Unknown corpus version")
    cases = {}
    for case in data["cases"]:
        key, group = case["id"], case["group"]
        if key in cases or group not in GROUPS or not isinstance(case["prompt"],str):
            raise ValueError("Invalid/duplicate case: " + key)
        if "expected" not in case:
            raise ValueError("Missing expected answer: " + key)
        cases[key] = case
    if len(cases) != 36 or any(sum(c["group"] == g for c in cases.values()) != 12 for g in GROUPS):
        raise ValueError("Expected 36 cases, 12 per group")
    return cases

def grade(case, response):
    if not isinstance(response,str):
        raise ValueError("Response must be raw text")
    try:
        result = parse_json(response)
    except (ValueError, RecursionError):
        return False, "malformed"
    answers = [case["expected"], *case.get("alternatives", [])]
    passed = any(equivalent(result, answer) for answer in answers)
    return passed, "correct" if passed else "incorrect"

def positive(row, field, *, zero=False):
    val = row.get(field)
    if val is None:
        return None
    if type(val) not in (int,float) or not math.isfinite(val) or val < 0 or (not zero and val == 0):
        raise ValueError("Invalid numeric field: " + field)
    return val

def load_results(text, cases):
    rows = {}
    run_id = None
    identity = None
    for num, line in enumerate(text.splitlines(),1):
        if not line.strip():
            continue
        row = parse_json(line)
        if not isinstance(row,dict) or row.get("schema_version") != SCHEMA:
            raise ValueError(f"Line {num}: wrong schema version")
        for field in ("run_id", "case_id", "model_id", "device_id", "runtime",
                      "backend_requested", "backend_actual", "model_sha256",
                      "config_id", "corpus_sha256"):
            if not isinstance(row.get(field),str) or not row[field]:
                raise ValueError(f"Line {num}: missing {field}")
        for field in ("model_sha256","corpus_sha256"):
            if not re.fullmatch(r"[a-f0-9]{64}",row[field]):
                raise ValueError(f"Line {num}: invalid {field}")
        key = row["case_id"],row.get("repeat")
        if key[0] not in cases or type(key[1]) is not int or key[1] < 1 or key in rows:
            raise ValueError(f"Line {num}: duplicate or invalid case/repeat")
        if type(row.get("synthetic")) is not bool or type(row.get("fallback")) is not bool:
            raise ValueError(f"Line {num}: missing synthetic/fallback boolean")
        if row.get("status") not in {"ok","error","cancelled","timeout","truncated"}:
            raise ValueError(f"Line {num}: invalid status")
        if not isinstance(row.get("answer"),str):
            raise ValueError(f"Line {num}: missing raw answer")
        for field in ("ttft_ms","elapsed_ms","decode_ms","peak_pss_mib",
                      "min_available_mib","output_tokens","input_tokens","energy_mwh"):
            positive(row,field,zero=field in ("output_tokens","energy_mwh","input_tokens","min_available_mib"))
        if row.get("thermal_max") is not None and row["thermal_max"] not in THERMAL:
            raise ValueError(f"Line {num}: invalid thermal_max")
        if row.get("ttft_ms") and row.get("elapsed_ms") and row["ttft_ms"] > row["elapsed_ms"]:
            raise ValueError(f"Line {num}: TTFT exceeds elapsed")
        for field in ("input_tokens","output_tokens"):
            if row.get(field) is not None and type(row[field]) is not int:
                raise ValueError(f"Line {num}: token counts must be integers")
        fields=("run_id","model_id","model_sha256","device_id","runtime","backend_requested",
                "config_id","corpus_sha256","synthetic")
        current=tuple(row[f] for f in fields)
        if identity is not None and identity != current:
            raise ValueError("One JSONL must hold exactly one run/config identity")
        identity=current
        run_id=row["run_id"]
        rows[key]=row
    if not rows:
        raise ValueError("No results")
    return rows

def percentile(values, p):
    if not values:
        return None
    vals=sorted(values)
    return vals[max(0,math.ceil(p*len(vals))-1)]

def summary(cases, rows):
    counts={g:{"correct":0,"total":0} for g in sorted(GROUPS)}
    malformed=errors=fallback=0
    elapsed=[]; ttft=[]; tps=[]; pss=[]; avail=[]; thermal=[]
    complete=True
    for (key, repeat),row in rows.items():
        success = row["status"] == "ok"
        correct,reason=grade(cases[key],row["answer"]) if success else (False,"failed")
        if repeat == 1:
            group=counts[cases[key]["group"]]
            group["correct"]+=int(correct);group["total"]+=1
        malformed+=int(reason=="malformed")
        errors+=int(not success)
        fallback+=int(row["fallback"] or row["backend_actual"] != row["backend_requested"])
        if success:
            for field,values in (("ttft_ms",ttft),("elapsed_ms",elapsed),("peak_pss_mib",pss),
                                 ("min_available_mib",avail)):
                if row.get(field) is None: complete=False
                else: values.append(row[field])
            if row.get("decode_ms") and row.get("output_tokens",0)>1:
                tps.append((row["output_tokens"]-1)*1000/row["decode_ms"])
            else: complete=False
            if row.get("thermal_max") is None: complete=False
            else: thermal.append(THERMAL[row["thermal_max"]])
    return {"quality":counts,"correct":sum(x["correct"] for x in counts.values()),
            "scored":sum(x["total"] for x in counts.values()),"malformed":malformed,
            "errors":errors,"fallback":fallback,"rows":len(rows),
            "elapsed_p50_ms":statistics.median(elapsed) if elapsed else None,
            "elapsed_p95_ms":percentile(elapsed,.95),
            "ttft_p50_ms":statistics.median(ttft) if ttft else None,
            "decode_p50_tps":statistics.median(tps) if tps else None,
            "peak_pss_mib":max(pss) if pss else None,
            "min_available_mib":min(avail) if avail else None,
            "thermal_max":max(thermal) if thermal else None,
            "telemetry_complete":complete}

def compare(cases, baseline, candidate, corpus_sha256):
    b=summary(cases,baseline);c=summary(cases,candidate)
    b0=next(iter(baseline.values()));c0=next(iter(candidate.values()))
    checks={}
    checks["real_measurements"]=not b0["synthetic"] and not c0["synthetic"]
    checks["corpus_match"]=b0["corpus_sha256"]==c0["corpus_sha256"]==corpus_sha256
    checks["same_device"]=b0["device_id"]==c0["device_id"]
    checks["same_model_and_config"]=all(b0[k]==c0[k] for k in ("model_sha256","config_id","runtime"))
    checks["cpu_baseline"]=b0["backend_requested"]=="cpu"
    checks["accelerator_candidate"]=c0["backend_requested"] in {"gpu","npu","hybrid"}
    required={(case,i) for case in cases for i in range(1,6)}
    checks["paired_five_repeats"]=set(baseline)==set(candidate)==required
    checks["no_errors_or_fallback"]=all(x[k]==0 for x in (b,c) for k in ("errors","fallback"))
    checks["quality_noninferior"]=(b["scored"]==c["scored"]==len(cases) and
        c["correct"]>=b["correct"]-1 and c["malformed"]<=b["malformed"])
    checks["quality_floor"]=c["correct"]>=26 # >=70% over 36
    checks["telemetry_complete"]=b["telemetry_complete"] and c["telemetry_complete"]
    def ratio(a,z): return a/z if a is not None and z not in (None,0) else None
    speed=ratio(c["decode_p50_tps"],b["decode_p50_tps"])
    elapsed=ratio(c["elapsed_p50_ms"],b["elapsed_p50_ms"])
    ttft=ratio(c["ttft_p50_ms"],b["ttft_p50_ms"])
    tail=ratio(c["elapsed_p95_ms"],b["elapsed_p95_ms"])
    checks["useful_speedup"]=bool((speed is not None and speed>=1.25) or
        (elapsed is not None and elapsed<=0.8) or (ttft is not None and ttft<=0.8))
    checks["tail_regression_le_10pct"]=tail is not None and tail<=1.10
    checks["candidate_memory_thermal"]=c["peak_pss_mib"] is not None and c["peak_pss_mib"]<=6656 and (
       c["min_available_mib"] is not None and c["min_available_mib"]>1536) and (
       c["thermal_max"] is not None and c["thermal_max"]<THERMAL["severe"])
    # Requires separate sustained run and proof of actual hardware execution; never certify automatically.
    return {"baseline":b,"candidate":c,
            "ratios":{"decode_candidate_over_cpu":speed,"elapsed_candidate_over_cpu":elapsed,
                      "ttft_candidate_over_cpu":ttft,"p95_candidate_over_cpu":tail},
            "checks":checks,"decision":"PRELIMINARY_PASS" if all(checks.values()) else "NOT_PROVEN",
            "required_manual":["Verify actual hardware execution and offload logs; no silent fallback.",
                               "20-minute sustained run; final 5 min throughput >=75% initial.",
                               "Audit raw prompts, output limits, seed and tokenizer, cancellation/unload.",
                               "Verify final quality on held-out prompts; not a certification of intelligence."]}

def main(argv=None):
    cli=argparse.ArgumentParser(description=__doc__)
    cli.add_argument("--cases",type=Path,default=ROOT/"cases.json")
    sub=cli.add_subparsers(dest="command",required=True)
    s=sub.add_parser("score");s.add_argument("run",type=Path)
    p=sub.add_parser("compare");p.add_argument("baseline",type=Path);p.add_argument("candidate",type=Path)
    args=cli.parse_args(argv)
    try:
        raw=args.cases.read_bytes()
        cases=load_cases(raw.decode("utf-8"))
        digest=hashlib.sha256(raw).hexdigest()
        if args.command=="score":
            rows=load_results(args.run.read_text(encoding="utf-8"),cases)
            if any(row["corpus_sha256"]!=digest for row in rows.values()):
                raise ValueError("Corpus checksum mismatch")
            output=summary(cases,rows)
        else:
            output=compare(cases,load_results(args.baseline.read_text(encoding="utf-8"),cases),
                           load_results(args.candidate.read_text(encoding="utf-8"),cases),digest)
        print(json.dumps(output,ensure_ascii=False,indent=2,allow_nan=False))
        return 0
    except (ValueError,KeyError,TypeError,OSError) as exc:
        print(f"Invalid benchmark data: {exc}",file=sys.stderr)
        return 2

if __name__=="__main__":
    raise SystemExit(main())
