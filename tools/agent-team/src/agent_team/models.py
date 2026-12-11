"""Model adapter supporting native Gemini API models and OpenAI-compatible Experimental Labs endpoints."""

from __future__ import annotations

import json
from collections.abc import AsyncGenerator
from typing import Any, Union

import httpx
from google.adk.models import BaseLlm
from google.adk.models.llm_request import LlmRequest
from google.adk.models.llm_response import LlmResponse
from google.genai import types

from .config import TeamConfig


def _serialize_openai_tools(llm_request: LlmRequest) -> list[dict[str, Any]]:
    """Convert ADK FunctionDeclarations to OpenAI chat-completions tool schemas."""
    tools_out: list[dict[str, Any]] = []
    if not llm_request.config or not getattr(llm_request.config, "tools", None):
        return tools_out
    for tool in llm_request.config.tools or []:
        for fd in getattr(tool, "function_declarations", None) or []:
            params = fd.parameters_json_schema
            if params is None and fd.parameters is not None:
                params = fd.parameters.model_dump(exclude_none=True)
            tools_out.append(
                {
                    "type": "function",
                    "function": {
                        "name": fd.name,
                        "description": fd.description or "",
                        "parameters": params or {"type": "object", "properties": {}},
                    },
                }
            )
    return tools_out


def _serialize_openai_messages(llm_request: LlmRequest) -> list[dict[str, Any]]:
    """Convert ADK LlmRequest contents (text, tool calls, tool responses) to OpenAI messages."""
    messages: list[dict[str, Any]] = []
    if llm_request.config and llm_request.config.system_instruction:
        messages.append(
            {"role": "system", "content": str(llm_request.config.system_instruction)}
        )
    for content in llm_request.contents or []:
        parts = content.parts or []
        role = "assistant" if content.role == "model" else "user"
        text_parts = [p.text for p in parts if getattr(p, "text", None)]
        fn_calls = [p.function_call for p in parts if getattr(p, "function_call", None)]
        fn_resps = [p.function_response for p in parts if getattr(p, "function_response", None)]

        if fn_calls:
            tool_calls_payload = [
                {
                    "id": fc.id or f"call_{idx}",
                    "type": "function",
                    "function": {
                        "name": fc.name,
                        "arguments": json.dumps(fc.args or {}, ensure_ascii=False),
                    },
                }
                for idx, fc in enumerate(fn_calls)
            ]
            messages.append(
                {
                    "role": "assistant",
                    "content": "\n".join(text_parts) if text_parts else None,
                    "tool_calls": tool_calls_payload,
                }
            )
        elif fn_resps:
            for idx, fr in enumerate(fn_resps):
                messages.append(
                    {
                        "role": "tool",
                        "tool_call_id": fr.id or f"call_{idx}",
                        "content": json.dumps(fr.response or {}, ensure_ascii=False, default=str),
                    }
                )
        elif text_parts:
            messages.append({"role": role, "content": "\n".join(text_parts)})
    return messages


def _strip_markdown_json_fence(text: str) -> str:
    """Strip optional ```json ... ``` fences from model output when JSON is expected."""
    stripped = text.strip()
    if stripped.startswith("```"):
        lines = stripped.splitlines()
        if lines and lines[0].startswith("```"):
            lines = lines[1:]
        if lines and lines[-1].strip() == "```":
            lines = lines[:-1]
        return "\n".join(lines).strip()
    return text


class OpenAICompatibleLlm(BaseLlm):
    """Lightweight BaseLlm adapter for OpenAI-compatible endpoints (free-gemini-api, Experimental Labs)."""

    api_base: str
    api_key: str
    extra_headers: dict[str, str] | None = None

    async def generate_content_async(
        self, llm_request: LlmRequest, stream: bool = False
    ) -> AsyncGenerator[LlmResponse, None]:
        messages = _serialize_openai_messages(llm_request)
        openai_tools = _serialize_openai_tools(llm_request)
        wants_json = bool(
            not openai_tools
            and llm_request.config
            and getattr(llm_request.config, "response_mime_type", None) == "application/json"
        )

        payload: dict[str, Any] = {
            "model": self.model,
            "messages": messages,
            "stream": False,
        }
        if openai_tools:
            payload["tools"] = openai_tools
        elif wants_json:
            payload["response_format"] = {"type": "json_object"}

        headers = {
            "Authorization": f"Bearer {self.api_key}",
            "Content-Type": "application/json",
        }
        if self.extra_headers:
            headers.update(self.extra_headers)

        endpoint = self.api_base.rstrip("/") + "/chat/completions"
        async with httpx.AsyncClient(timeout=300.0) as client:
            resp = await client.post(
                endpoint,
                headers=headers,
                json=payload,
            )
            resp.raise_for_status()
            data = resp.json()

        msg = data["choices"][0]["message"]
        parts_out: list[types.Part] = []
        if msg.get("content"):
            content_text = _strip_markdown_json_fence(msg["content"]) if wants_json else msg["content"]
            parts_out.append(types.Part(text=content_text))
        for tc in msg.get("tool_calls") or []:
            fn = tc.get("function") or {}
            raw_args = fn.get("arguments") or "{}"
            try:
                parsed_args = json.loads(raw_args) if isinstance(raw_args, str) else dict(raw_args)
            except json.JSONDecodeError:
                parsed_args = {}
            parts_out.append(
                types.Part(
                    function_call=types.FunctionCall(
                        id=tc.get("id"),
                        name=fn.get("name", ""),
                        args=parsed_args,
                    )
                )
            )
        if not parts_out:
            parts_out.append(types.Part(text=""))

        yield LlmResponse(content=types.Content(role="model", parts=parts_out))


def is_free_gemini_healthy(config: TeamConfig, timeout_seconds: float = 1.5) -> bool:
    """Return True when the local free-gemini-api server is reachable and has active workers."""
    if not config.has_free_gemini_api():
        return False
    base = config.free_gemini_api_base.rstrip("/")
    if base.endswith("/v1"):
        base = base[:-3]
    health_url = f"{base}/health"
    try:
        with httpx.Client(timeout=timeout_seconds) as client:
            resp = client.get(health_url)
            if resp.status_code != 200:
                return False
            data = resp.json()
            if isinstance(data, dict):
                for key in ("cookie_accounts_in_pool", "active_workers", "healthy_workers", "workers"):
                    val = data.get(key)
                    if isinstance(val, int) and val <= 0:
                        return False
                    if isinstance(val, list) and len(val) == 0:
                        return False
            return True
    except Exception:
        return False


def _free_gemini_model_id(model_name: str) -> str:
    """Map default gemini-4-neon to gemini-4-neon-thinking-high for maximum reasoning depth."""
    if model_name == "gemini-4-neon":
        return "gemini-4-neon-thinking-high"
    return model_name


def build_free_gemini_adapters(
    config: TeamConfig, *, session_prefix: str = "agent_team"
) -> tuple[OpenAICompatibleLlm, OpenAICompatibleLlm]:
    """Create orchestrator and worker adapters backed by local free-gemini-api (neon-high default)."""
    if not config.has_free_gemini_api():
        raise ValueError("FREE_GEMINI_API_BASE is required for free-gemini-api.")
    orch = OpenAICompatibleLlm(
        model=_free_gemini_model_id(config.investigator_model),
        api_base=config.free_gemini_api_base,
        api_key=config.free_gemini_api_key or "free-gemini",
        extra_headers={"X-Session-ID": f"{session_prefix}-orch"},
    )
    worker = OpenAICompatibleLlm(
        model=_free_gemini_model_id(config.verifier_model),
        api_base=config.free_gemini_api_base,
        api_key=config.free_gemini_api_key or "free-gemini",
        extra_headers={"X-Session-ID": f"{session_prefix}-worker"},
    )
    return orch, worker


def build_explabs_adapters(config: TeamConfig) -> tuple[OpenAICompatibleLlm, OpenAICompatibleLlm]:
    """Create orchestrator and worker OpenAICompatibleLlm adapters backed by EXPLABS_API_KEY."""
    if not config.has_experimental_api():
        raise ValueError("EXPLABS_API_KEY and EXPERIMENTAL_API_BASE are required for Experimental Labs failover.")
    orch = OpenAICompatibleLlm(
        model=config.investigator_model,
        api_base=config.experimental_api_base,
        api_key=config.experimental_api_key,
    )
    worker = OpenAICompatibleLlm(
        model=config.verifier_model,
        api_base=config.experimental_api_base,
        api_key=config.experimental_api_key,
    )
    return orch, worker


def resolve_model(model_name: str, config: TeamConfig) -> Union[str, BaseLlm]:
    """Return a Gemini model ID directly or wrap non-Gemini models in OpenAICompatibleLlm."""
    if model_name.startswith("gemini-"):
        return model_name
    if not config.has_experimental_api():
        raise ValueError(
            f"Non-Gemini model '{model_name}' requires EXPERIMENTAL_API_BASE and EXPERIMENTAL_API_KEY."
        )
    return OpenAICompatibleLlm(
        model=model_name,
        api_base=config.experimental_api_base,
        api_key=config.experimental_api_key,
    )
