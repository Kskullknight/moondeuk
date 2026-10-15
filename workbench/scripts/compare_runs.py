#!/usr/bin/env python3
"""개념 단위 실험(워크벤치) 결과 비교 — runs/*.json 여러 개를 읽어 슬롯(갈래)별 지표 표를 마크다운으로 낸다.

표준 라이브러리만 쓴다. 입력은 WorkbenchRunResponse 와 같은 모양의 파일(워크벤치가 저장한 그대로).
개념 파이프라인(meta.concepts 가 있는 슬롯)은 개념 수(병합 전→후)·커버리지·연결 오류(자동/사람 MISMATCH)·
정답 중복·초과·개념 밖 문항·호출 수·추정 토큰·시간·비용을, 그 외 슬롯(대조군 cluster 등)은 공통 열만 채운다.

사용:  python3 workbench/scripts/compare_runs.py workbench/runs/<runId>.json [...]
       python3 workbench/scripts/compare_runs.py --all workbench/runs      # 디렉터리 전부
       --label <runId>=<표시 이름>  (여러 번 가능)   --json  (표 대신 JSON 행 출력)
"""
import argparse
import json
import pathlib
import sys


def load(path):
    with open(path, encoding="utf-8") as f:
        return json.load(f)


def grade_counts(run, slot):
    grades = (run.get("grades") or {}).get(slot) or {}
    values = list(grades.values())
    return {
        "pass": values.count("PASS"),
        "fail": values.count("FAIL"),
        "mismatch": values.count("MISMATCH"),
        "wrong_removal": values.count("WRONG_REMOVAL"),
        "graded": len([v for v in values if v != "WRONG_REMOVAL"]),
    }


def row_of(run, slot, item, label):
    meta = item.get("meta") or {}
    quizzes = item.get("quizzes") or []
    steps = item.get("steps") or []
    metrics = (run.get("metrics") or {}).get(slot) or {}
    cost = (run.get("costs") or {}).get(slot) or {}
    grades = grade_counts(run, slot)
    concept = "concepts" in meta and isinstance(meta.get("concepts"), list) and meta.get("conceptGroups") is not None
    verify = meta.get("verify") if concept and isinstance(meta.get("verify"), dict) else None
    row = {
        "run": label,
        "slot": slot,
        "pipeline": next((s.get("pipeline") for s in run.get("slots") or [] if s.get("key") == slot), slot),
        "status": item.get("status"),
        "quizzes": len(quizzes),
        "concepts_before": meta.get("conceptCountBeforeMerge") if concept else None,
        "concepts": meta.get("conceptCount") if concept else None,
        "covered": len((meta.get("coverage") or {}).get("withQuiz") or []) if concept else None,
        "uncovered": len((meta.get("coverage") or {}).get("without") or []) if concept else None,
        "link_errors_auto": len(meta.get("linkErrors") or []) if concept else None,
        "mismatch_human": grades["mismatch"],
        "fail_human": grades["fail"],
        "graded": grades["graded"],
        "answer_dup_groups": len(meta.get("answerDuplicates") or []) if concept else metrics.get("duplicatePairs"),
        "overflow": len(meta.get("overflowQuizzes") or []) if concept else None,
        "orphan_quizzes": sum(1 for q in quizzes if q.get("conceptIndex") is None) if concept else None,
        "fragments": meta.get("fragmentCount") if concept else None,
        "groups": len(item.get("groups") or []),
        "llm_calls": len(steps),
        "est_tokens": sum((s.get("inputTokens") or 0) + (s.get("outputTokens") or 0) for s in steps),
        "duration_s": round((item.get("durationMs") or 0) / 1000, 1),
        "cost_usd": cost.get("costUsd"),
        "ungrounded": len(meta.get("ungroundedConcepts") or []) if concept else None,
        "invalid_refs": len(meta.get("invalidFragmentRefs") or []) if concept else None,
        # 과생성 → 규칙 판정 → 제거 (meta.verify) — 판정을 끈 슬롯은 생성 수만
        "generated": verify.get("generated") if verify else None,
        "removed_rule": verify.get("removedByRule") if verify and verify.get("enabled") else None,
        "removed_overflow": verify.get("removedByOverflow") if verify and verify.get("enabled") else None,
        "wrong_removal": grades["wrong_removal"] if verify and verify.get("enabled") else None,
    }
    return row


COLUMNS = [
    ("run", "실행"), ("slot", "슬롯"), ("status", "상태"), ("quizzes", "문항"),
    ("concepts_before", "개념(전)"), ("concepts", "개념(후)"), ("covered", "커버"), ("uncovered", "미출제"),
    ("link_errors_auto", "연결오류(자동)"), ("mismatch_human", "불일치(사람)"), ("fail_human", "FAIL(사람)"), ("graded", "채점"),
    ("answer_dup_groups", "정답중복"), ("overflow", "초과"), ("orphan_quizzes", "개념밖"),
    ("fragments", "조각"), ("groups", "구간"), ("llm_calls", "호출"), ("est_tokens", "추정토큰"),
    ("duration_s", "초"), ("cost_usd", "비용$"), ("ungrounded", "근거없음"), ("invalid_refs", "범위밖번호"),
    ("generated", "생성"), ("removed_rule", "규칙제거"), ("removed_overflow", "초과제거"), ("wrong_removal", "잘못제거(사람)"),
]


def fmt(value):
    if value is None:
        return "–"
    if isinstance(value, float):
        return f"{value:.4f}" if value < 1 else f"{value:.1f}"
    return str(value)


def markdown(rows):
    head = "| " + " | ".join(name for _, name in COLUMNS) + " |"
    sep = "|" + "|".join("---" for _ in COLUMNS) + "|"
    body = ["| " + " | ".join(fmt(row.get(key)) for key, _ in COLUMNS) + " |" for row in rows]
    return "\n".join([head, sep, *body])


def main(argv):
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("paths", nargs="*", help="runs/<runId>.json 파일들")
    parser.add_argument("--all", metavar="DIR", help="디렉터리의 *.json 전부")
    parser.add_argument("--label", action="append", default=[], metavar="RUNID=NAME", help="실행 표시 이름")
    parser.add_argument("--json", action="store_true", help="마크다운 대신 JSON 행 출력")
    args = parser.parse_args(argv)

    paths = [pathlib.Path(p) for p in args.paths]
    if args.all:
        paths += sorted(pathlib.Path(args.all).glob("*.json"))
    if not paths:
        parser.error("비교할 파일이 없습니다")
    labels = dict(item.split("=", 1) for item in args.label if "=" in item)

    rows = []
    for path in paths:
        run = load(path)
        run_id = run.get("runId") or path.stem
        label = labels.get(run_id) or run.get("label") or run_id[:8]
        for slot, item in (run.get("pipelines") or {}).items():
            rows.append(row_of(run, slot, item, label))
    if args.json:
        print(json.dumps(rows, ensure_ascii=False, indent=2))
    else:
        print(markdown(rows))
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
