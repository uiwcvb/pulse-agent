/**
 * Pure wire-protocol helpers for OpenAI-compatible & Mistral chat-completions endpoints.
 * Keeps `openai_adapter.mjs` lean (<1000 lines) and independently unit-testable.
 */

/**
 * Extract reasoning & text chunks from an OpenAI-compatible or Mistral-style streaming `delta`.
 * Supports:
 * - `delta.reasoning_content` / `delta.reasoning` / `delta.thinking` (string or nested)
 * - `delta.reasoning_details` (array of `{ text | summary | thinking }`)
 * - Mistral La Plateforme array `delta.content`:
 *   `[{ type: "thinking"|"think", thinking: string | [{ type: "text", text: "..." }], closed?: boolean }]`
 *   and `{ type: "text", text: "..." }`
 */
export function extractDeltaReasoningAndText(delta) {
  if (!delta || typeof delta !== 'object') return { rChunk: '', tChunk: '' };
  const rParts = [];
  const tParts = [];

  const collectNestedText = (val, target) => {
    if (typeof val === 'string') {
      if (val) target.push(val);
      return;
    }
    if (Array.isArray(val)) {
      for (const item of val) collectNestedText(item, target);
      return;
    }
    if (val && typeof val === 'object') {
      if (typeof val.text === 'string' && val.text) target.push(val.text);
      else if (val.thinking != null) collectNestedText(val.thinking, target);
      else if (typeof val.content === 'string' && val.content) target.push(val.content);
      else if (typeof val.summary === 'string' && val.summary) target.push(val.summary);
    }
  };

  if (typeof delta.reasoning_content === 'string' && delta.reasoning_content) {
    rParts.push(delta.reasoning_content);
  } else if (typeof delta.reasoning === 'string' && delta.reasoning) {
    rParts.push(delta.reasoning);
  } else if (delta.thinking != null) {
    collectNestedText(delta.thinking, rParts);
  }
  if (Array.isArray(delta.reasoning_details)) {
    collectNestedText(delta.reasoning_details, rParts);
  }

  if (typeof delta.content === 'string') {
    if (delta.content) tParts.push(delta.content);
  } else if (Array.isArray(delta.content)) {
    for (const part of delta.content) {
      if (typeof part === 'string') {
        if (part) tParts.push(part);
        continue;
      }
      if (!part || typeof part !== 'object') continue;
      const pType = String(part.type || '').toLowerCase();
      if (pType === 'thinking' || pType === 'think' || pType === 'reasoning') {
        collectNestedText(part.thinking ?? part.text ?? part.content, rParts);
      } else if (pType === 'text' || pType === 'output_text' || typeof part.text === 'string') {
        if (typeof part.text === 'string' && part.text) tParts.push(part.text);
      }
    }
  }

  return { rChunk: rParts.join(''), tChunk: tParts.join('') };
}

/**
 * Whether an upstream endpoint accepts the DeepSeek-style `assistant.reasoning_content` wire field
 * during active in-turn tool continuations.
 * Strict OpenAI-schema providers (Mistral `api.mistral.ai`, OpenAI, Anthropic, Google) enforce
 * `extra="forbid"` and reject `reasoning_content` with HTTP 422/400.
 */
export function supportsWireReasoningContent(baseUrl, modelId = '') {
  const host = String(baseUrl || '').toLowerCase();
  if (
    host.includes('mistral.ai') ||
    host.includes('mistral') ||
    host.includes('api.openai.com') ||
    host.includes('api.anthropic.com') ||
    host.includes('generativelanguage.googleapis.com')
  ) {
    return false;
  }
  const m = String(modelId || '').toLowerCase();
  if (m.startsWith('zai-glm-') || m.startsWith('mistral') || m.startsWith('ministral') || m.startsWith('magistral')) {
    return false;
  }
  return true;
}

/**
 * Return a shallow copy of wire messages with all `reasoning_content` keys removed.
 */
export function stripWireReasoningContent(messages) {
  if (!Array.isArray(messages)) return [];
  return messages.map((m) => {
    if (!m || typeof m !== 'object' || !('reasoning_content' in m)) return m;
    const copy = { ...m };
    delete copy.reasoning_content;
    return copy;
  });
}

export function isReasoningContentRejectedError(status, errText) {
  if (status !== 400 && status !== 422) return false;
  const s = String(errText || '').toLowerCase();
  return s.includes('reasoning_content') && (s.includes('extra_forbidden') || s.includes('extra inputs') || s.includes('unknown') || s.includes('not permitted') || s.includes('unrecognized'));
}

/**
 * Whether upstream natively honors `prompt_cache_key` for KV-cache replica affinity.
 * Verified HTTP 200 on Mistral (`api.mistral.ai` incl. `zai-glm-5-3-flash`) and OpenAI (`api.openai.com`).
 */
export function supportsPromptCacheKey(baseUrl) {
  const host = String(baseUrl || '').toLowerCase();
  return host.includes('mistral.ai') || host.includes('api.openai.com');
}

export function buildPromptCacheKey(sessionId, modelId = '') {
  const sid = String(sessionId || 'default').replace(/[^a-zA-Z0-9_.:-]/g, '_').slice(0, 64);
  const mid = String(modelId || '').replace(/[^a-zA-Z0-9_.:-]/g, '_').slice(0, 48);
  return mid ? `pulse:${sid}:${mid}` : `pulse:${sid}`;
}

export function isPromptCacheKeyRejectedError(status, errText) {
  if (status !== 400 && status !== 422) return false;
  const s = String(errText || '').toLowerCase();
  return s.includes('prompt_cache_key');
}

/**
 * Watermark block eviction for historical tool images:
 * Keeps prefix 100% immutable across consecutive visual turns instead of mutating
 * older messages on every single screenshot (which previously shattered KV cache every step).
 * - <= 8 images: fold 0 (0 prefix mutations)
 * - > 8 images: fold in fixed chunks of 4 (`foldCount = floor((N - 5) / 4) * 4`), keeping 5..8 latest images.
 */
export function selectKeptImageKeys(allImageCoords) {
  const list = Array.isArray(allImageCoords) ? allImageCoords : [];
  if (list.length <= 8) return new Set(list);
  const foldCount = Math.floor((list.length - 5) / 4) * 4;
  return new Set(list.slice(foldCount));
}
