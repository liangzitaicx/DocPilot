#!/usr/bin/env python3
"""DocPilot 离线评测脚本：上传仿真文档、执行固定问答集合并输出 RAG 质量与缓存指标。"""

import argparse
import json
import math
import mimetypes
import sys
import time
import urllib.error
import urllib.request
import uuid
from datetime import datetime, timezone
from pathlib import Path


REPORT_PATH = Path(__file__).resolve().parent / "report.json"
READY_TIMEOUT_SECONDS = 300
POLL_INTERVAL_SECONDS = 2.0
DEFAULT_HTTP_TIMEOUT = 60.0
STREAM_TIMEOUT_SECONDS = 150.0


class EvalError(RuntimeError):
    """表示评测过程中的可预期失败，便于在命令行输出明确原因。"""


def parse_args():
    """解析命令行参数并返回 Namespace。"""
    parser = argparse.ArgumentParser(description="DocPilot 离线评测脚本（仅使用 Python 标准库）")
    parser.add_argument("--base-url", default="http://localhost:8080", help="后端服务基础地址")
    parser.add_argument("--username", default="editor_a", help="登录用户名")
    parser.add_argument("--password", default="123456", help="登录密码")
    parser.add_argument("--dataset", default="eval/dataset.jsonl", help="固定评测集 JSONL 路径")
    parser.add_argument("--docs-dir", default="eval/docs", help="待上传的 Markdown 文档目录")
    parser.add_argument(
        "--keep-kb",
        action="store_true",
        help="保留本次创建的临时评测知识库；默认在结束后自动删除",
    )
    return parser.parse_args()


def load_dataset(path):
    """读取并校验 JSONL 评测集，返回按文件顺序排列的题目列表。"""
    dataset_path = Path(path)
    if not dataset_path.is_file():
        raise EvalError(f"评测集不存在: {dataset_path}")
    items = []
    seen_ids = set()
    with dataset_path.open("r", encoding="utf-8") as handle:
        for line_number, raw_line in enumerate(handle, start=1):
            line = raw_line.strip()
            if not line:
                continue
            try:
                item = json.loads(line)
            except json.JSONDecodeError as exc:
                raise EvalError(f"评测集第 {line_number} 行不是合法 JSON: {exc}") from exc
            if not isinstance(item, dict):
                raise EvalError(f"评测集第 {line_number} 行不是 JSON 对象")
            for field in ("id", "type", "question", "expected_doc_titles", "should_refuse"):
                if field not in item:
                    raise EvalError(f"评测集第 {line_number} 行缺少字段: {field}")
            if item["type"] not in ("semantic", "exact", "trap"):
                raise EvalError(f"评测集第 {line_number} 行 type 非法: {item['type']}")
            if item["id"] in seen_ids:
                raise EvalError(f"评测集存在重复 id: {item['id']}")
            if not isinstance(item["question"], str) or not item["question"].strip():
                raise EvalError(f"评测题 {item['id']} 的 question 为空")
            if not isinstance(item["expected_doc_titles"], list):
                raise EvalError(f"评测题 {item['id']} 的 expected_doc_titles 必须是数组")
            if not isinstance(item["should_refuse"], bool):
                raise EvalError(f"评测题 {item['id']} 的 should_refuse 必须是布尔值")
            seen_ids.add(item["id"])
            items.append(item)
    if not items:
        raise EvalError("评测集为空")
    return items


def api_request(
    base_url,
    method,
    path,
    token=None,
    payload=None,
    raw_body=None,
    content_type=None,
    timeout=DEFAULT_HTTP_TIMEOUT,
):
    """调用 JSON API，校验 HTTP 状态与 ApiResponse.code，并返回 data 字段。"""
    url = base_url.rstrip("/") + path
    headers = {"Accept": "application/json"}
    if token:
        headers["Authorization"] = f"Bearer {token}"

    data = raw_body
    if payload is not None:
        data = json.dumps(payload, ensure_ascii=False).encode("utf-8")
        headers["Content-Type"] = "application/json"
    elif content_type:
        headers["Content-Type"] = content_type

    request = urllib.request.Request(url, data=data, headers=headers, method=method)
    try:
        with urllib.request.urlopen(request, timeout=timeout) as response:
            raw_response = response.read()
    except urllib.error.HTTPError as exc:
        error_body = exc.read().decode("utf-8", errors="replace")
        raise EvalError(
            f"{method} {path} 返回 HTTP {exc.code}: {error_body[:500]}"
        ) from exc
    except (urllib.error.URLError, TimeoutError, OSError) as exc:
        reason = getattr(exc, "reason", exc)
        raise EvalError(f"{method} {path} 请求失败: {reason}") from exc

    if not raw_response:
        return None
    try:
        envelope = json.loads(raw_response.decode("utf-8"))
    except (UnicodeDecodeError, json.JSONDecodeError) as exc:
        raise EvalError(f"{method} {path} 返回内容不是合法 JSON: {exc}") from exc
    if not isinstance(envelope, dict) or envelope.get("code") != 0:
        code = envelope.get("code") if isinstance(envelope, dict) else "unknown"
        message = envelope.get("message") if isinstance(envelope, dict) else str(envelope)[:200]
        raise EvalError(f"{method} {path} 业务失败: code={code}, message={message}")
    return envelope.get("data")


def login(base_url, username, password):
    """登录评测账号并返回 JWT 访问令牌。"""
    data = api_request(
        base_url,
        "POST",
        "/api/auth/login",
        payload={"username": username, "password": password},
    )
    if not isinstance(data, dict) or not data.get("token"):
        raise EvalError("登录响应缺少 token")
    return data["token"]


def create_temp_kb(base_url, token):
    """创建供本次评测使用的 DEPT 临时知识库并返回 (kb_id, kb_name)。"""
    kb_name = f"docpilot-eval-{uuid.uuid4().hex[:8]}"
    data = api_request(
        base_url,
        "POST",
        "/api/kbs",
        token=token,
        payload={
            "name": kb_name,
            "description": "DocPilot 离线评测临时知识库",
            "visibility": "DEPT",
        },
    )
    if not isinstance(data, dict) or data.get("id") is None:
        raise EvalError("创建临时知识库响应缺少 id")
    return int(data["id"]), kb_name


def build_multipart(path):
    """将单个 Markdown 文件编码为 multipart/form-data 请求体，返回 (body, content_type)。"""
    boundary = "----DocPilotEval" + uuid.uuid4().hex
    filename = path.name
    mime_type = mimetypes.guess_type(filename)[0] or "text/markdown"
    prefix = (
        f"--{boundary}\r\n"
        f'Content-Disposition: form-data; name="file"; filename="{filename}"\r\n'
        f"Content-Type: {mime_type}\r\n\r\n"
    ).encode("utf-8")
    suffix = f"\r\n--{boundary}--\r\n".encode("ascii")
    body = prefix + path.read_bytes() + suffix
    return body, f"multipart/form-data; boundary={boundary}"


def upload_document(base_url, token, kb_id, path):
    """上传单个文档并返回 (document_id, 上传接口耗时毫秒)。"""
    body, content_type = build_multipart(path)
    started = time.perf_counter()
    data = api_request(
        base_url,
        "POST",
        f"/api/kbs/{kb_id}/documents",
        token=token,
        raw_body=body,
        content_type=content_type,
        timeout=DEFAULT_HTTP_TIMEOUT,
    )
    elapsed_ms = (time.perf_counter() - started) * 1000.0
    if not isinstance(data, dict) or not isinstance(data.get("document"), dict):
        raise EvalError(f"上传 {path.name} 响应缺少 document")
    document_id = data["document"].get("id")
    if document_id is None:
        raise EvalError(f"上传 {path.name} 响应缺少 document.id")
    return int(document_id), elapsed_ms


def list_documents(base_url, token, kb_id):
    """分页拉取临时知识库下的全部文档元数据并返回列表。"""
    documents = []
    page = 0
    while True:
        data = api_request(
            base_url,
            "GET",
            f"/api/kbs/{kb_id}/documents?page={page}&size=100",
            token=token,
        )
        batch = data if isinstance(data, list) else []
        documents.extend(batch)
        if len(batch) < 100:
            break
        page += 1
    return documents


def wait_for_documents_ready(base_url, token, kb_id, expected_ids, timeout_seconds=READY_TIMEOUT_SECONDS):
    """轮询文档列表直到全部上传文档进入 READY，遇 FAILED 或超时立即报告原因。"""
    deadline = time.monotonic() + timeout_seconds
    while True:
        documents = list_documents(base_url, token, kb_id)
        by_id = {int(doc["id"]): doc for doc in documents if isinstance(doc, dict) and doc.get("id") is not None}

        failed_details = []
        for document_id in expected_ids:
            doc = by_id.get(document_id)
            if doc and doc.get("status") == "FAILED":
                failed_details.append(
                    f"{doc.get('title', document_id)}(id={document_id}): "
                    f"{doc.get('errorMsg') or '无错误详情'}"
                )
        if failed_details:
            raise EvalError("文档摄取失败: " + "; ".join(failed_details))

        all_ready = all(
            document_id in by_id and by_id[document_id].get("status") == "READY"
            for document_id in expected_ids
        )
        if all_ready:
            return [by_id[document_id] for document_id in expected_ids]

        if time.monotonic() >= deadline:
            states = ", ".join(
                f"{by_id[document_id].get('title', document_id)}={by_id[document_id].get('status')}"
                for document_id in expected_ids
                if document_id in by_id
            )
            missing = [document_id for document_id in expected_ids if document_id not in by_id]
            raise EvalError(
                f"等待文档 READY 超时（{timeout_seconds} 秒）: {states or '列表为空'}; 缺失文档ID={missing}"
            )
        time.sleep(POLL_INTERVAL_SECONDS)


def iter_sse_events(stream):
    """逐行读取 SSE 字节流，按空行分隔并产出 (event, data) 元组。"""
    event_name = None
    data_lines = []
    while True:
        raw_line = stream.readline()
        if not raw_line:
            break
        line = raw_line.decode("utf-8", errors="replace").rstrip("\r\n")
        if line == "":
            if data_lines:
                yield event_name or "message", "\n".join(data_lines)
            event_name = None
            data_lines = []
            continue
        if line.startswith(":"):
            continue
        field, separator, value = line.partition(":")
        if separator and value.startswith(" "):
            value = value[1:]
        if field == "event":
            event_name = value
        elif field == "data":
            data_lines.append(value)
    if data_lines:
        yield event_name or "message", "\n".join(data_lines)


def stream_chat(base_url, token, question, kb_ids, session_id=None, timeout=STREAM_TIMEOUT_SECONDS):
    """调用 SSE 流式问答接口并解析 meta、delta、citations、done 事件。"""
    payload = {"question": question, "kbIds": kb_ids}
    if session_id:
        payload["sessionId"] = session_id
    request = urllib.request.Request(
        base_url.rstrip("/") + "/api/chat/stream",
        data=json.dumps(payload, ensure_ascii=False).encode("utf-8"),
        headers={
            "Authorization": f"Bearer {token}",
            "Content-Type": "application/json",
            "Accept": "text/event-stream",
        },
        method="POST",
    )

    started = time.perf_counter()
    meta = None
    citations = []
    done = None
    deltas = []
    error_payload = None
    event_names = []
    max_attempts = 6
    for attempt in range(1, max_attempts + 1):
        meta = None
        citations = []
        done = None
        deltas = []
        error_payload = None
        event_names = []
        try:
            with urllib.request.urlopen(request, timeout=timeout) as response:
                for event_name, data_text in iter_sse_events(response):
                    event_names.append(event_name)
                    try:
                        event_data = json.loads(data_text)
                    except json.JSONDecodeError as exc:
                        raise EvalError(
                            f"SSE 事件 {event_name} 数据不是合法 JSON: {data_text[:200]}"
                        ) from exc
                    if event_name == "meta":
                        meta = event_data
                    elif event_name == "delta":
                        text = event_data.get("text", "") if isinstance(event_data, dict) else ""
                        deltas.append(text if isinstance(text, str) else "")
                    elif event_name == "citations":
                        citations = event_data if isinstance(event_data, list) else []
                    elif event_name == "done":
                        done = event_data
                    elif event_name == "error":
                        error_payload = event_data
            break
        except urllib.error.HTTPError as exc:
            error_body = exc.read().decode("utf-8", errors="replace")
            if exc.code == 429 and attempt < max_attempts:
                wait_seconds = 15
                print(
                    f"[eval] 触发 429 限流，等待 {wait_seconds}s 后重试（第 {attempt}/{max_attempts} 次）...",
                    file=sys.stderr,
                    flush=True,
                )
                time.sleep(wait_seconds)
                started = time.perf_counter()
                continue
            raise EvalError(f"问答流式接口返回 HTTP {exc.code}: {error_body[:500]}") from exc
        except (urllib.error.URLError, TimeoutError, OSError) as exc:
            reason = getattr(exc, "reason", exc)
            raise EvalError(f"问答流式接口请求失败: {reason}") from exc
    elapsed_ms = (time.perf_counter() - started) * 1000.0

    if error_payload is not None:
        raise EvalError(f"问答 SSE 返回 error 事件: {error_payload}")
    if not isinstance(meta, dict) or not isinstance(done, dict):
        raise EvalError(f"问答 SSE 缺少 meta 或 done 事件，实际事件: {event_names}")
    return {
        "meta": meta,
        "citations": citations if isinstance(citations, list) else [],
        "done": done,
        "answer": "".join(deltas),
        "deltas": deltas,
        "client_elapsed_ms": round(elapsed_ms, 3),
        "event_names": event_names,
    }


def percentile(values, percentile_value):
    """按最近秩法计算百分位数，输入为空时返回 0.0。"""
    if not values:
        return 0.0
    ordered = sorted(float(value) for value in values)
    rank = max(1, math.ceil(percentile_value / 100.0 * len(ordered)))
    return ordered[min(rank, len(ordered)) - 1]


def safe_ratio(numerator, denominator):
    """计算比例，分母为 0 时返回 0.0。"""
    return float(numerator) / float(denominator) if denominator else 0.0


def summarize_metrics(results, cache_checks, upload_latencies_ms):
    """根据逐题结果、缓存复查结果和上传耗时汇总评测指标。"""
    non_trap = [item for item in results if item["type"] != "trap"]
    traps = [item for item in results if item["type"] == "trap"]
    non_trap_count = len(non_trap)
    trap_count = len(traps)

    recall_hits = sum(1 for item in non_trap if item["first_hit_rank"] is not None)
    reciprocal_sum = sum(
        1.0 / item["first_hit_rank"]
        for item in non_trap
        if item["first_hit_rank"] is not None
    )
    trap_refused = sum(1 for item in traps if item["refused"])
    valid_citation_count = sum(1 for item in non_trap if item["invalid_citations_removed"] == 0)
    no_unverified_count = sum(1 for item in non_trap if len(item["unverified_tokens"]) == 0)

    miss_latencies = [
        float(item["latency_ms"])
        for item in non_trap
        if not item["cache_hit"] and isinstance(item["latency_ms"], (int, float))
    ]
    cache_hit_count = sum(1 for item in cache_checks if item["cache_hit"])
    cache_latencies = [
        float(item["latency_ms"])
        for item in cache_checks
        if item["cache_hit"] and isinstance(item["latency_ms"], (int, float))
    ]

    return {
        "upload_p95_ms": round(percentile(upload_latencies_ms, 95), 3),
        "recall_at_5": round(safe_ratio(recall_hits, non_trap_count), 6),
        "recall_at_5_hits": recall_hits,
        "non_trap_count": non_trap_count,
        "mrr_at_5": round(safe_ratio(reciprocal_sum, non_trap_count), 6),
        "trap_refusal_accuracy": round(safe_ratio(trap_refused, trap_count), 6),
        "trap_refused_count": trap_refused,
        "trap_count": trap_count,
        "citation_validity_rate": round(safe_ratio(valid_citation_count, non_trap_count), 6),
        "citation_valid_count": valid_citation_count,
        "no_unverified_tokens_rate": round(safe_ratio(no_unverified_count, non_trap_count), 6),
        "no_unverified_tokens_count": no_unverified_count,
        "avg_latency_ms_cache_miss": (
            round(sum(miss_latencies) / len(miss_latencies), 3) if miss_latencies else None
        ),
        "cache_miss_latency_samples": len(miss_latencies),
        "cache_hit_attempts": len(cache_checks),
        "cache_hit_count": cache_hit_count,
        "cache_verified": len(cache_checks) == 5 and cache_hit_count == 5,
        "cache_hit_avg_latency_ms": (
            round(sum(cache_latencies) / len(cache_latencies), 3) if cache_latencies else None
        ),
    }


def format_markdown_report(report):
    """将评测报告渲染为适合终端展示的 Markdown 汇总表格。"""
    metrics = report["metrics"]
    distribution = report["dataset"]["distribution"]
    cache_avg = metrics["cache_hit_avg_latency_ms"]
    miss_avg = metrics["avg_latency_ms_cache_miss"]
    miss_avg_text = f"{miss_avg:.2f} ms" if miss_avg is not None else "N/A"
    cache_avg_text = f"{cache_avg:.2f} ms" if cache_avg is not None else "N/A"
    cache_verified_text = "是" if metrics["cache_verified"] else "否"

    lines = [
        "# DocPilot 离线评测汇总",
        "",
        f"- 评测集总条数：{report['dataset']['total']}（semantic {distribution['semantic']} / "
        f"exact {distribution['exact']} / trap {distribution['trap']}）",
        f"- 临时知识库：{report['knowledge_base']['id']}（{report['knowledge_base']['name']}）",
        f"- 上传文档数量：{len(report['documents'])}",
        "",
        "| 指标 | 结果 |",
        "|---|---|",
        f"| 上传 p95 耗时 | {metrics['upload_p95_ms']:.2f} ms |",
        f"| Recall@5 | {metrics['recall_at_5'] * 100:.2f}% "
        f"({metrics['recall_at_5_hits']}/{metrics['non_trap_count']}) |",
        f"| MRR@5 | {metrics['mrr_at_5']:.4f} |",
        f"| 陷阱题拒答准确率 | {metrics['trap_refusal_accuracy'] * 100:.2f}% "
        f"({metrics['trap_refused_count']}/{metrics['trap_count']}) |",
        f"| 引用合法率 | {metrics['citation_validity_rate'] * 100:.2f}% "
        f"({metrics['citation_valid_count']}/{metrics['non_trap_count']}) |",
        f"| 无未核实关键数字比例 | {metrics['no_unverified_tokens_rate'] * 100:.2f}% "
        f"({metrics['no_unverified_tokens_count']}/{metrics['non_trap_count']}) |",
        f"| 平均响应耗时（未命中缓存） | {miss_avg_text} |",
        f"| 缓存命中验证 | {metrics['cache_hit_count']}/{metrics['cache_hit_attempts']} "
        f"（5/5 全部命中：{cache_verified_text}） |",
        f"| 缓存命中平均耗时 | {cache_avg_text} |",
    ]
    return "\n".join(lines)


def run_eval(args):
    """执行完整离线评测流程，写出 report.json 并返回进程退出码。"""
    base_url = args.base_url.rstrip("/")
    dataset = load_dataset(args.dataset)
    docs_dir = Path(args.docs_dir)
    if not docs_dir.is_dir():
        raise EvalError(f"文档目录不存在: {docs_dir}")
    doc_paths = sorted(path for path in docs_dir.glob("*.md") if path.is_file())
    if not doc_paths:
        raise EvalError(f"文档目录中没有 Markdown 文件: {docs_dir}")
    if len(doc_paths) != 10:
        print(f"提示: 当前文档目录包含 {len(doc_paths)} 份文档，固定评测集预期为 10 份", file=sys.stderr)

    distribution = {"semantic": 0, "exact": 0, "trap": 0}
    for item in dataset:
        distribution[item["type"]] += 1

    token = login(base_url, args.username, args.password)
    kb_id = None
    kb_name = None
    try:
        kb_id, kb_name = create_temp_kb(base_url, token)
        print(f"已创建临时评测知识库: id={kb_id}, name={kb_name}")

        upload_latencies_ms = []
        uploaded_ids = []
        upload_records = []
        for path in doc_paths:
            document_id, upload_ms = upload_document(base_url, token, kb_id, path)
            upload_latencies_ms.append(upload_ms)
            uploaded_ids.append(document_id)
            upload_records.append(
                {
                    "id": document_id,
                    "title": path.name,
                    "upload_latency_ms": round(upload_ms, 3),
                }
            )
        print(f"已上传 {len(doc_paths)} 份文档，等待全部进入 READY...")
        ready_docs = wait_for_documents_ready(base_url, token, kb_id, uploaded_ids)
        by_id = {int(doc["id"]): doc for doc in ready_docs}
        documents_detail = []
        for upload_record in upload_records:
            doc = by_id[upload_record["id"]]
            documents_detail.append(
                {
                    "id": upload_record["id"],
                    "title": doc.get("title", upload_record["title"]),
                    "fileType": doc.get("fileType"),
                    "fileSize": doc.get("fileSize"),
                    "status": doc.get("status"),
                    "chunkCount": doc.get("chunkCount"),
                    "uploadLatencyMs": upload_record["upload_latency_ms"],
                }
            )

        results = []
        for item in dataset:
            session_id = f"eval-{item['id']}-{uuid.uuid4().hex[:8]}"
            try:
                chat = stream_chat(
                    base_url,
                    token,
                    item["question"],
                    [kb_id],
                    session_id=session_id,
                )
            except EvalError as exc:
                raise EvalError(f"评测题 {item['id']} 请求失败: {exc}") from exc

            meta = chat["meta"]
            citations = chat["citations"]
            done = chat["done"]
            expected_titles = item["expected_doc_titles"]
            first_hit_rank = None
            matched_doc_title = None
            if item["type"] != "trap" and expected_titles:
                for position, citation in enumerate(citations[:5], start=1):
                    if not isinstance(citation, dict):
                        continue
                    doc_title = citation.get("docTitle")
                    if doc_title in expected_titles:
                        first_hit_rank = position
                        matched_doc_title = doc_title
                        break

            invalid_removed = int(done.get("invalidCitationsRemoved", 0) or 0)
            unverified_tokens = done.get("unverifiedTokens") or []
            refused = bool(meta.get("refused", False))
            cache_hit = bool(meta.get("cacheHit", False))
            results.append(
                {
                    "id": item["id"],
                    "type": item["type"],
                    "question": item["question"],
                    "expected_doc_titles": expected_titles,
                    "should_refuse": item["should_refuse"],
                    "meta": meta,
                    "citations": citations,
                    "done": done,
                    "answer": chat["answer"],
                    "refused": refused,
                    "cache_hit": cache_hit,
                    "invalid_citations_removed": invalid_removed,
                    "unverified_tokens": unverified_tokens,
                    "latency_ms": done.get("latencyMs"),
                    "client_elapsed_ms": chat["client_elapsed_ms"],
                    "first_hit_rank": first_hit_rank,
                    "reciprocal_rank": round(1.0 / first_hit_rank, 6) if first_hit_rank else 0.0,
                    "matched_doc_title": matched_doc_title,
                    "retrieval_hit": first_hit_rank is not None,
                    "event_names": chat["event_names"],
                }
            )

        # 固定选择前 5 条高置信通过的非陷阱题复查缓存（优先精确题，再按题号排序）。
        high_confidence_candidates = [
            item
            for item in results
            if item["type"] != "trap"
            and not item["refused"]
            and not item["cache_hit"]
            and item["invalid_citations_removed"] == 0
            and len(item["unverified_tokens"]) == 0
            and bool(item["answer"].strip())
        ]
        high_confidence_candidates.sort(
            key=lambda item: (0 if item["type"] == "exact" else 1, item["id"])
        )
        cache_candidates = high_confidence_candidates[:5]

        cache_checks = []
        for original in cache_candidates:
            try:
                repeat = stream_chat(
                    base_url,
                    token,
                    original["question"],
                    [kb_id],
                    session_id=f"eval-cache-{original['id']}-{uuid.uuid4().hex[:8]}",
                )
            except EvalError as exc:
                raise EvalError(f"缓存复查题 {original['id']} 请求失败: {exc}") from exc
            repeat_meta = repeat["meta"]
            repeat_done = repeat["done"]
            cache_checks.append(
                {
                    "id": original["id"],
                    "type": original["type"],
                    "question": original["question"],
                    "cache_hit": bool(repeat_meta.get("cacheHit", False)),
                    "refused": bool(repeat_meta.get("refused", False)),
                    "meta": repeat_meta,
                    "done": repeat_done,
                    "citations": repeat["citations"],
                    "answer": repeat["answer"],
                    "latency_ms": repeat_done.get("latencyMs"),
                    "client_elapsed_ms": repeat["client_elapsed_ms"],
                }
            )

        metrics = summarize_metrics(results, cache_checks, upload_latencies_ms)
        report = {
            "generated_at": datetime.now(timezone.utc).isoformat(timespec="seconds"),
            "base_url": base_url,
            "username": args.username,
            "dataset": {
                "path": str(Path(args.dataset)),
                "total": len(dataset),
                "distribution": distribution,
            },
            "knowledge_base": {
                "id": kb_id,
                "name": kb_name,
                "requested_keep_kb": bool(args.keep_kb),
            },
            "documents": documents_detail,
            "upload_latencies_ms": [round(value, 3) for value in upload_latencies_ms],
            "metrics": metrics,
            "results": results,
            "cache_checks": cache_checks,
        }
        REPORT_PATH.write_text(
            json.dumps(report, ensure_ascii=False, indent=2) + "\n",
            encoding="utf-8",
        )
        print(format_markdown_report(report))
        print(f"\n完整明细已保存: {REPORT_PATH}")
        return 0
    finally:
        if kb_id is not None:
            if args.keep_kb:
                print(f"已保留临时评测知识库: id={kb_id}, name={kb_name}")
            else:
                try:
                    api_request(base_url, "DELETE", f"/api/kbs/{kb_id}", token=token)
                    print(f"已清理临时评测知识库: id={kb_id}")
                except Exception as exc:  # noqa: BLE001 - 清理失败只告警，不覆盖主流程结果
                    print(f"警告: 清理临时评测知识库 {kb_id} 失败: {exc}", file=sys.stderr)


def main():
    """脚本入口：解析参数、执行评测并返回进程退出码。"""
    args = parse_args()
    try:
        return run_eval(args)
    except EvalError as exc:
        print(f"评测失败: {exc}", file=sys.stderr)
        return 1
    except KeyboardInterrupt:
        print("评测被用户中断", file=sys.stderr)
        return 130


if __name__ == "__main__":
    sys.exit(main())
